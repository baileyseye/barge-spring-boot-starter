package io.github.baileyseye.migration.core.load;

import io.github.baileyseye.migration.config.BargeMigrationProperties;
import io.github.baileyseye.migration.core.exception.MigrationException;
import io.github.baileyseye.migration.core.model.TablePlan;
import io.github.baileyseye.migration.core.reader.RangeRowReader;
import io.github.baileyseye.migration.core.retry.ChunkRetryExecutor;
import io.github.baileyseye.migration.core.writer.TargetWriter;
import io.github.baileyseye.migration.job.MigrationAuditRepository;
import io.github.baileyseye.migration.job.MigrationJobState;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.OptionalLong;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Loads one table through several independent key ranges.
 *
 * <p>Ranges never overlap. Resume is decided per range from {@code MAX(key)} in the target, so a
 * failed or cancelled parallel load can be restarted without an extra bookkeeping table. Progress
 * and audit updates are throttled to at most one write per second; the reported ETA is therefore
 * approximate.
 */
public class RangeTableLoader {

  private static final Logger log = LoggerFactory.getLogger(RangeTableLoader.class);
  private static final long PROGRESS_INTERVAL_NANOS = 1_000_000_000L;

  private final BargeMigrationProperties properties;
  private final ThreadLocal<Boolean> shutdownTimedOut = ThreadLocal.withInitial(() -> false);
  private volatile boolean sharedPoolWarningLogged;

  public RangeTableLoader(BargeMigrationProperties properties) {
    this.properties = properties;
  }

  /** Returns whether the last range load on this thread left workers running after the timeout. */
  public boolean isShutdownTimedOut() {
    return shutdownTimedOut.get();
  }

  /** Clears the shutdown-timeout marker before a new migration starts on this thread. */
  public void resetShutdownTimeout() {
    shutdownTimedOut.set(false);
  }

  /**
   * Loads a table and returns the number of rows written.
   *
   * @param baseRows rows already loaded across previous tables, used for progress reporting
   * @param lock advisory lock checked before every range page; {@code null} disables the check
   */
  public long load(
    String jobId,
    TablePlan plan,
    long baseRows,
    RangeRowReader reader,
    TargetWriter writer,
    ChunkRetryExecutor retryExecutor,
    TransactionTemplate transactionTemplate,
    MigrationJobState state,
    MigrationAuditRepository auditRepository,
    TargetWriter.AdvisoryLock lock) {
    OptionalLong sourceMin = reader.minKey(plan.sourceTable(), plan.sourceKeyColumn());
    OptionalLong sourceMax = reader.maxKey(plan.sourceTable(), plan.sourceKeyColumn());

    if (sourceMin.isEmpty() || sourceMax.isEmpty()) {
      log.info("Range load {}: source table is empty", plan.targetTable());

      return 0;
    }

    int configuredWorkers = Math.max(properties.getRangeParallelism(), 1);
    int workers = configuredWorkers;

    if (configuredWorkers > 1) {
      OptionalLong rowCount = countRows(reader, plan, sourceMin.getAsLong(), sourceMax.getAsLong());

      if (rowCount != null && rowCount.isPresent()) {
        if (rowCount.getAsLong() <= 0) {
          return 0;
        }

        workers = (int) Math.min(configuredWorkers, rowCount.getAsLong());
      }
    }

    warnAboutSharedPool(workers);
    List<Range> ranges = RangeSplitter.split(sourceMin.getAsLong(), sourceMax.getAsLong(), workers);

    if (!writer.supportsChunkReconciliation() && properties.getRetry().getMaxAttempts() > 1) {
      log.warn("Range load {}: the target writer cannot reconcile retried chunks; "
        + "chunk retries are disabled", plan.targetTable());
    }

    if (ranges.isEmpty()) {
      return 0;
    }

    ExecutorService executor = Executors.newFixedThreadPool(ranges.size(),
      threadFactory(plan.targetTable()));
    AtomicLong totalRows = new AtomicLong();
    AtomicLong lastKey = new AtomicLong(Long.MIN_VALUE);
    AtomicLong lastProgress = new AtomicLong();
    AtomicReference<Throwable> failure = new AtomicReference<>();
    AtomicBoolean stopping = new AtomicBoolean();
    List<Future<?>> futures = new ArrayList<>();

    log.info("Range load {}: ranges={}, source={}..{}", plan.targetTable(), ranges.size(),
      sourceMin.getAsLong(), sourceMax.getAsLong());

    for (Range range : ranges) {
      futures.add(executor.submit(() -> {
        loadRange(jobId, plan, baseRows, range, reader, writer, retryExecutor,
          transactionTemplate, state, auditRepository, lock, totalRows, lastKey,
          failure, stopping, lastProgress);

        return null;
      }));
    }

    long loadTimeoutSeconds = properties.getRangeLoadTimeoutSeconds();
    long deadline = loadTimeoutSeconds > 0
      ? System.nanoTime() + TimeUnit.SECONDS.toNanos(loadTimeoutSeconds)
      : 0L;

    try {
      for (Future<?> future : futures) {
        if (deadline == 0L) {
          future.get();
          continue;
        }

        long remaining = deadline - System.nanoTime();

        if (remaining <= 0) {
          throw new TimeoutException("range-load-timeout-seconds budget exhausted");
        }

        future.get(remaining, TimeUnit.NANOSECONDS);
      }
    } catch (ExecutionException exception) {
      failure.compareAndSet(null, exception.getCause());
    } catch (TimeoutException exception) {
      failure.compareAndSet(null, new MigrationException(
        "Parallel load of table '" + plan.targetTable()
          + "' timed out waiting for range workers", exception));
    } catch (InterruptedException exception) {
      Thread.currentThread().interrupt();
      failure.compareAndSet(null, new MigrationException(
        "Parallel load of table '" + plan.targetTable() + "' was interrupted", exception));
    } finally {
      stopping.set(true);

      if (failure.get() != null) {
        futures.forEach(future -> future.cancel(true));
      }

      executor.shutdownNow();
      awaitTermination(executor, plan.targetTable(), futures);
    }

    Throwable throwable = failure.get();

    if (throwable instanceof RuntimeException runtimeException) {
      throw runtimeException;
    }

    if (throwable instanceof Error error) {
      throw error;
    }

    if (throwable != null) {
      throw new MigrationException(
        "Parallel load of table '" + plan.targetTable() + "' failed", throwable);
    }

    long loaded = totalRows.get();
    state.progress(plan.targetTable(), baseRows + loaded);
    auditRepository.updateProgress(jobId, plan.targetTable(),
      state.getTablesTotal() == null ? 0 : state.getTablesTotal(),
      state.getTablesCompleted(), baseRows + loaded);
    log.debug("Range load {} completed: {} rows, lastKey={}", plan.targetTable(), loaded,
      lastKey.get());

    return loaded;
  }

  private void loadRange(
    String jobId,
    TablePlan plan,
    long baseRows,
    Range range,
    RangeRowReader reader,
    TargetWriter writer,
    ChunkRetryExecutor retryExecutor,
    TransactionTemplate transactionTemplate,
    MigrationJobState state,
    MigrationAuditRepository auditRepository,
    TargetWriter.AdvisoryLock lock,
    AtomicLong totalRows,
    AtomicLong lastKey,
    AtomicReference<Throwable> failure,
    AtomicBoolean stopping,
    AtomicLong lastProgress) {
    Long after = properties.isResumeEnabled()
      ? resumePoint(writer, plan, range)
      : before(range.from());
    int maxAttempts = writer.supportsChunkReconciliation()
      ? properties.getRetry().getMaxAttempts()
      : 1;

    try {
      while (!stopping.get() && failure.get() == null) {
        if (lock != null) {
          lock.verify();
        }

        state.checkCancelled();

        Long pageAfter = after;
        AtomicInteger attempts = new AtomicInteger();
        List<Map<String, Object>> page = retryExecutor.execute(
          "range chunk of " + plan.targetTable(), maxAttempts,
          () -> readAndWrite(plan, range, pageAfter, reader, writer, transactionTemplate,
            attempts.getAndIncrement()));

        if (page.isEmpty()) {
          return;
        }

        Long nextValue = keyOf(page.get(page.size() - 1), plan.sourceKeyColumn());

        if (nextValue == null) {
          throw new MigrationException("Row of table '" + plan.sourceTable()
            + "' has no numeric key '" + plan.sourceKeyColumn() + "'");
        }

        after = nextValue;
        long loaded = totalRows.addAndGet(page.size());
        lastKey.accumulateAndGet(nextValue, Math::max);
        reportProgress(jobId, plan, baseRows, loaded, state, auditRepository, lastProgress);
      }
    } catch (Throwable throwable) {
      failure.compareAndSet(null, throwable);
      stopping.set(true);
    }
  }

  private Long resumePoint(TargetWriter writer, TablePlan plan, Range range) {
    OptionalLong resume = writer.maxKeyBetween(
      plan.targetTable(), plan.targetKeyColumn(), range.from(), range.to());

    return resume.isPresent() ? resume.getAsLong() : before(range.from());
  }

  private List<Map<String, Object>> readAndWrite(
    TablePlan plan,
    Range range,
    Long after,
    RangeRowReader reader,
    TargetWriter writer,
    TransactionTemplate transactionTemplate,
    int attempt) {
    List<Map<String, Object>> page = reader.readPage(
      plan.sourceTable(), plan.sourceColumns(), plan.sourceKeyColumn(), after, range.to(),
      properties.getChunkSize());

    if (page.isEmpty()) {
      return page;
    }

    Long lastKey = keyOf(page.get(page.size() - 1), plan.sourceKeyColumn());

    if (lastKey == null) {
      throw new MigrationException("Row of table '" + plan.sourceTable()
        + "' has no numeric key '" + plan.sourceKeyColumn() + "'");
    }

    if (attempt > 0 && writer.supportsChunkReconciliation()) {
      OptionalLong existing = writer.countKeysBetween(
        plan.targetTable(), plan.targetKeyColumn(), after, lastKey);

      if (existing.isPresent()) {
        if (existing.getAsLong() == page.size()) {
          return page;
        }

        if (existing.getAsLong() != 0) {
          throw new MigrationException("Retry of range chunk for table '" + plan.targetTable()
            + "' found " + existing.getAsLong() + " rows in the target instead of 0 or "
            + page.size());
        }
      }
    }

    transactionTemplate.executeWithoutResult(status -> {
      long copied = writer.write(plan, page);

      if (copied != page.size()) {
        throw new MigrationException("COPY into '" + plan.targetTable() + "' wrote " + copied
          + " rows instead of " + page.size());
      }
    });

    return page;
  }

  private void reportProgress(
    String jobId,
    TablePlan plan,
    long baseRows,
    long loaded,
    MigrationJobState state,
    MigrationAuditRepository auditRepository,
    AtomicLong lastProgress) {
    long now = System.nanoTime();
    long previous = lastProgress.get();

    if (now - previous < PROGRESS_INTERVAL_NANOS || !lastProgress.compareAndSet(previous, now)) {
      return;
    }

    long overall = baseRows + loaded;
    state.progress(plan.targetTable(), overall);
    auditRepository.updateProgress(jobId, plan.targetTable(),
      state.getTablesTotal() == null ? 0 : state.getTablesTotal(),
      state.getTablesCompleted(), overall);
  }

  private Long keyOf(Map<String, Object> row, String keyColumn) {
    Object value = row.get(keyColumn);

    if (value == null) {
      value = row.entrySet().stream()
        .filter(entry -> entry.getKey().equalsIgnoreCase(keyColumn))
        .map(Map.Entry::getValue)
        .findFirst()
        .orElse(null);
    }

    if (value == null) {
      return null;
    }

    if (value instanceof Number number) {
      return number.longValue();
    }

    try {
      return Long.parseLong(value.toString());
    } catch (NumberFormatException exception) {
      throw new MigrationException("Key column '" + keyColumn + "' is not numeric: " + value,
        exception);
    }
  }

  private void awaitTermination(
    ExecutorService executor,
    String table,
    List<Future<?>> futures) {
    long timeout = Math.max(properties.getShutdownTimeoutSeconds(), 0);
    boolean interrupted = Thread.interrupted();

    try {
      if (!executor.awaitTermination(timeout, TimeUnit.SECONDS)) {
        shutdownTimedOut.set(true);
        long unfinished = futures.stream().filter(future -> !future.isDone()).count();
        log.error("Range load {}: {} range worker(s) did not stop within {} second(s)",
          table, unfinished, timeout);
      }
    } catch (InterruptedException exception) {
      shutdownTimedOut.set(true);
      interrupted = true;
      log.error("Interrupted while waiting for range workers of table {}", table);
    } finally {
      if (interrupted) {
        Thread.currentThread().interrupt();
      }
    }
  }

  private OptionalLong countRows(
    RangeRowReader reader,
    TablePlan plan,
    long minimum,
    long maximum) {
    try {
      return reader.countRows(plan.sourceTable(), plan.sourceKeyColumn(), minimum, maximum);
    } catch (RuntimeException exception) {
      log.debug("Unable to count rows for range splitting of table {}; using the key span",
        plan.targetTable(), exception);

      return OptionalLong.empty();
    }
  }

  private void warnAboutSharedPool(int workers) {
    String targetUrl = properties.getTarget().getUrl();

    if (workers <= 1 || sharedPoolWarningLogged || (targetUrl != null && !targetUrl.isBlank())) {
      return;
    }

    sharedPoolWarningLogged = true;
    log.warn("range-parallelism={} uses a shared target DataSource. Make sure its pool has at "
      + "least {} connections, or set barge.migration.target.url to run a dedicated pool.",
      workers, workers + 1);
  }

  private Long before(long from) {
    return from == Long.MIN_VALUE ? null : from - 1;
  }

  private ThreadFactory threadFactory(String table) {
    AtomicInteger counter = new AtomicInteger();

    return runnable -> {
      Thread thread = new Thread(runnable,
        "barge-range-" + table + "-" + counter.incrementAndGet());
      thread.setDaemon(true);

      return thread;
    };
  }
}
