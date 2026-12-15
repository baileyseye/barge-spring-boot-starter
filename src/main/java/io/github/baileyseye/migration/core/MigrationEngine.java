package io.github.baileyseye.migration.core;

import io.github.baileyseye.migration.config.BargeMigrationProperties;
import io.github.baileyseye.migration.core.exception.MigrationConfigurationException;
import io.github.baileyseye.migration.core.exception.MigrationConflictException;
import io.github.baileyseye.migration.core.exception.MigrationException;
import io.github.baileyseye.migration.core.exception.MigrationValidationException;
import io.github.baileyseye.migration.core.guard.OracleSourceGuard;
import io.github.baileyseye.migration.core.load.RangeTableLoader;
import io.github.baileyseye.migration.core.model.MigrationReport;
import io.github.baileyseye.migration.core.model.TablePlan;
import io.github.baileyseye.migration.core.model.TableReport;
import io.github.baileyseye.migration.core.model.ValidationResult;
import io.github.baileyseye.migration.core.plan.TablePlanner;
import io.github.baileyseye.migration.core.reader.RangeRowReader;
import io.github.baileyseye.migration.core.reader.RowReader;
import io.github.baileyseye.migration.core.retry.ChunkRetryExecutor;
import io.github.baileyseye.migration.core.script.SqlScriptRunner;
import io.github.baileyseye.migration.core.validate.MigrationValidator;
import io.github.baileyseye.migration.core.writer.TargetWriter;
import io.github.baileyseye.migration.job.MigrationAuditRepository;
import io.github.baileyseye.migration.job.MigrationJobState;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.OptionalLong;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Executes a table migration.
 *
 * <p>The engine is stateless apart from in-flight job state; it is safe to reuse between runs.
 */
public class MigrationEngine {

  private static final Logger log = LoggerFactory.getLogger(MigrationEngine.class);
  private static final String MODE = "initial-load";
  private static final long PROGRESS_INTERVAL_NANOS = 1_000_000_000L;

  private final BargeMigrationProperties properties;
  private final TablePlanner planner;
  private final RowReader rowReader;
  private final TargetWriter targetWriter;
  private final MigrationValidator validator;
  private final MigrationAuditRepository auditRepository;
  private final ChunkRetryExecutor retryExecutor;
  private final TransactionTemplate targetTransactionTemplate;
  private final OracleSourceGuard sourceGuard;
  private final SqlScriptRunner sqlScriptRunner;
  private final RangeTableLoader rangeTableLoader;

  public MigrationEngine(
    BargeMigrationProperties properties,
    TablePlanner planner,
    RowReader rowReader,
    TargetWriter targetWriter,
    MigrationValidator validator,
    MigrationAuditRepository auditRepository,
    ChunkRetryExecutor retryExecutor,
    TransactionTemplate targetTransactionTemplate,
    OracleSourceGuard sourceGuard,
    SqlScriptRunner sqlScriptRunner,
    RangeTableLoader rangeTableLoader) {
    this.properties = properties;
    this.planner = planner;
    this.rowReader = rowReader;
    this.targetWriter = targetWriter;
    this.validator = validator;
    this.auditRepository = auditRepository;
    this.retryExecutor = retryExecutor;
    this.targetTransactionTemplate = targetTransactionTemplate;
    this.sourceGuard = sourceGuard;
    this.sqlScriptRunner = sqlScriptRunner;
    this.rangeTableLoader = rangeTableLoader;
  }

  /**
   * Builds the migration plan without acquiring the lock, reading rows or writing to the target.
   * Intended for a pre-window dry run that surfaces coverage and type problems early.
   *
   * @since 1.0.0
   */
  public List<TablePlan> plan(String requestedTable) {
    return planner.buildPlans(requestedTable);
  }

  public MigrationReport migrate(
    String jobId,
    String requestedTable,
    MigrationJobState state) {
    String mode = MODE;
    Instant startedAt = Instant.now();
    rangeTableLoader.resetShutdownTimeout();
    state.checkCancelled();
    TargetWriter.AdvisoryLock lock = acquireLock();
    boolean preLoadApplied = false;
    boolean postLoadApplied = false;
    ScheduledExecutorService heartbeat = startHeartbeat(jobId);

    try {
      verifyLock(lock);
      state.checkCancelled();
      OracleSourceGuard.Snapshot snapshot = sourceGuard.capture();
      auditRepository.recordSourceScn(jobId, snapshot.scn());
      state.phase("PLANNING");
      List<List<TablePlan>> batches;
      List<TablePlan> plans;

      if (properties.getTableParallelism() > 1) {
        batches = planner.buildPlanBatches(requestedTable);
        plans = batches.stream().flatMap(List::stream).toList();
      } else {
        plans = planner.buildPlans(requestedTable);
        batches = plans.isEmpty() ? List.of() : List.of(plans);
      }

      state.tablesTotal(plans.size());

      if (plans.isEmpty()) {
        String message = "Migration job " + jobId + " has no tables to load; check "
          + "include-tables, exclude-tables, table-mapping and the target schema";

        if (properties.isFailOnEmptyPlan()) {
          throw new MigrationConfigurationException(message);
        }

        log.warn(message);

        return new MigrationReport(jobId, mode, "SUCCEEDED", startedAt, Instant.now(), 0,
          false, List.of(), null);
      }

      List<String> skippedObjects = planner.drainPlanningNotes();

      if (skippedObjects != null && !skippedObjects.isEmpty()) {
        auditRepository.recordSkippedObjects(jobId, skippedObjects);
      }

      state.phase("PREPARE_TARGET");
      List<String> tablesToReload = validateTargetState(plans);

      state.checkCancelled();
      state.phase("PRE_LOAD_SQL");
      sqlScriptRunner.runPreLoad(properties.getPreLoadSql());
      preLoadApplied = hasText(properties.getPreLoadSql());

      state.checkCancelled();

      if (properties.isTruncateBeforeLoad()) {
        state.phase("TRUNCATE_TARGET");
        truncateTarget(plans);
      } else if (!tablesToReload.isEmpty()) {
        state.phase("TRUNCATE_TARGET");
        log.warn("Truncating non-resumable target table(s) before reload: {}", tablesToReload);
        targetWriter.truncate(tablesToReload);
      }

      AtomicLong totalRows = new AtomicLong();
      List<TableReport> tableReports = new ArrayList<>(plans.size());

      for (List<TablePlan> batch : batches) {
        state.checkCancelled();
        state.phase("LOADING");
        tableReports.addAll(loadBatch(jobId, batch, state, totalRows, lock));
      }

      sourceGuard.verify(snapshot);

      state.phase("POST_LOAD_SQL");
      sqlScriptRunner.runPostLoad(properties.getPostLoadSql());
      postLoadApplied = hasText(properties.getPostLoadSql());
      verifyLock(lock);

      boolean validated = validate(jobId, plans, state);
      sourceGuard.verify(snapshot);
      vacuum(plans, state);
      MigrationReport report = new MigrationReport(
        jobId, mode, "SUCCEEDED", startedAt, Instant.now(), totalRows.get(), validated,
        tableReports, null);
      log.info("Migration job {} finished: {} rows across {} tables", jobId, totalRows.get(), plans.size());

      return report;
    } catch (RuntimeException | Error failure) {
      if (preLoadApplied && !postLoadApplied) {
        if (rangeTableLoader.isShutdownTimedOut()) {
          log.error("Skipping failure SQL because range workers may still be writing; "
            + "repair the target manually after the process is restarted");
        } else {
          runFailureScript(failure);
        }
      }

      throw failure;
    } finally {
      stopHeartbeat(heartbeat);
      releaseLock(lock);
    }
  }

  private ScheduledExecutorService startHeartbeat(String jobId) {
    Duration interval = properties.getAudit().getHeartbeatInterval();

    if (interval == null || interval.isZero()) {
      return null;
    }

    ScheduledExecutorService scheduler = Executors.newSingleThreadScheduledExecutor(runnable -> {
      Thread thread = new Thread(runnable, "barge-heartbeat");
      thread.setDaemon(true);

      return thread;
    });
    long intervalMillis = Math.max(interval.toMillis(), 1L);
    scheduler.scheduleWithFixedDelay(() -> {
      try {
        auditRepository.touch(jobId);
      } catch (RuntimeException exception) {
        log.warn("Unable to refresh audit heartbeat for migration job {}", jobId, exception);
      }
    }, intervalMillis, intervalMillis, TimeUnit.MILLISECONDS);

    return scheduler;
  }

  private void stopHeartbeat(ScheduledExecutorService heartbeat) {
    if (heartbeat != null) {
      heartbeat.shutdownNow();
    }
  }

  private void runFailureScript(Throwable failure) {
    String location = properties.getFailureSql();

    if (location == null || location.isBlank()) {
      return;
    }

    try {
      sqlScriptRunner.runFailure(location);
    } catch (RuntimeException compensationFailure) {
      failure.addSuppressed(compensationFailure);
      log.error("Failure SQL script '{}' also failed; the original migration error is preserved",
        location, compensationFailure);
    }
  }

  private void releaseLock(TargetWriter.AdvisoryLock lock) {
    if (lock == null) {
      return;
    }

    if (rangeTableLoader.isShutdownTimedOut()) {
      log.error("Range workers did not terminate in time; keeping the PostgreSQL advisory lock "
        + "until the JVM exits to prevent a concurrent migration");

      return;
    }

    lock.close();
  }

  private boolean hasText(String value) {
    return value != null && !value.isBlank();
  }

  private List<TableReport> loadBatch(
    String jobId,
    List<TablePlan> batch,
    MigrationJobState state,
    AtomicLong totalRows,
    TargetWriter.AdvisoryLock lock) {
    if (batch.isEmpty()) {
      return List.of();
    }

    if (properties.getTableParallelism() <= 1 || batch.size() == 1) {
      List<TableReport> reports = new ArrayList<>(batch.size());

      for (TablePlan plan : batch) {
        reports.add(loadAndFinalizeTable(jobId, plan, state, totalRows, lock));
      }

      return reports;
    }

    int workers = Math.min(properties.getTableParallelism(), batch.size());
    AtomicInteger threadCounter = new AtomicInteger();
    ThreadFactory threadFactory = runnable -> {
      Thread thread = new Thread(runnable,
        "barge-table-" + threadCounter.incrementAndGet());
      thread.setDaemon(true);

      return thread;
    };
    ExecutorService executor = Executors.newFixedThreadPool(workers, threadFactory);
    List<Future<TableReport>> futures = new ArrayList<>(batch.size());

    try {
      for (TablePlan plan : batch) {
        futures.add(executor.submit(
          () -> loadAndFinalizeTable(jobId, plan, state, totalRows, lock)));
      }

      List<TableReport> reports = new ArrayList<>(batch.size());

      for (Future<TableReport> future : futures) {
        reports.add(future.get());
      }

      return reports;
    } catch (ExecutionException exception) {
      futures.forEach(future -> future.cancel(true));
      Throwable cause = exception.getCause();

      if (cause instanceof RuntimeException runtimeException) {
        throw runtimeException;
      }

      if (cause instanceof Error error) {
        throw error;
      }

      throw new MigrationException("Parallel table load failed", cause);
    } catch (InterruptedException exception) {
      Thread.currentThread().interrupt();
      futures.forEach(future -> future.cancel(true));
      throw new MigrationException("Parallel table load was interrupted", exception);
    } finally {
      executor.shutdownNow();
      awaitTableExecutorTermination(executor);
    }
  }

  private TableReport loadAndFinalizeTable(
    String jobId,
    TablePlan plan,
    MigrationJobState state,
    AtomicLong totalRows,
    TargetWriter.AdvisoryLock lock) {
    long started = System.currentTimeMillis();

    try {
      verifyLock(lock);
      state.checkCancelled();
      TableReport report = loadTable(jobId, plan, state, totalRows, lock);
      targetWriter.restartSequences(plan.targetTable());

      if (properties.isAnalyzeAfterLoad()) {
        targetWriter.analyze(plan.targetTable());
      }

      state.tableCompleted();
      auditRepository.recordTable(jobId, plan.sourceTable(), report);
      auditRepository.updateProgress(jobId, plan.targetTable(),
        state.getTablesTotal() == null ? 0 : state.getTablesTotal(),
        state.getTablesCompleted(), totalRows.get());

      return report;
    } catch (RuntimeException | Error failure) {
      try {
        auditRepository.recordTableFailure(jobId, plan.sourceTable(), plan.targetTable(),
          System.currentTimeMillis() - started, failure.getMessage());
      } catch (RuntimeException auditFailure) {
        failure.addSuppressed(auditFailure);
        log.warn("Unable to store failed table audit for '{}'", plan.targetTable(), auditFailure);
      }

      throw failure;
    }
  }

  private void awaitTableExecutorTermination(ExecutorService executor) {
    long timeout = Math.max(properties.getShutdownTimeoutSeconds(), 0);
    boolean interrupted = Thread.interrupted();

    try {
      if (!executor.awaitTermination(timeout, TimeUnit.SECONDS)) {
        rangeTableLoader.markShutdownTimedOut();
        log.error("Parallel table workers did not stop within {} second(s)", timeout);
      }
    } catch (InterruptedException exception) {
      interrupted = true;
      rangeTableLoader.markShutdownTimedOut();
      log.error("Interrupted while waiting for parallel table workers");
    } finally {
      if (interrupted) {
        Thread.currentThread().interrupt();
      }
    }
  }

  private TableReport loadTable(
    String jobId,
    TablePlan plan,
    MigrationJobState state,
    AtomicLong totalRows,
    TargetWriter.AdvisoryLock lock) {
    long started = System.currentTimeMillis();

    if (plan.keyset() && properties.getRangeParallelism() > 1) {
      if (rowReader instanceof RangeRowReader rangeReader && targetWriter.supportsRangeResume()) {
        long loaded = rangeTableLoader.load(jobId, plan, totalRows.get(), rangeReader,
          targetWriter, retryExecutor, targetTransactionTemplate, state, auditRepository, lock);
        totalRows.addAndGet(loaded);
        long duration = System.currentTimeMillis() - started;
        log.info("Table {} loaded: {} rows in {} ms ({} ranges)", plan.targetTable(), loaded,
          duration, properties.getRangeParallelism());

        return TableReport.succeeded(plan.targetTable(), loaded, duration);
      }

      log.warn("range-parallelism={} is configured but the reader or writer does not support "
          + "range loading; using a single stream for table {}", properties.getRangeParallelism(),
        plan.targetTable());
    }

    AtomicLong tableRows = new AtomicLong();
    Long afterKey = null;

    if (plan.keyset() && properties.isResumeEnabled()) {
      OptionalLong max = targetWriter.maxKey(plan.targetTable(), plan.targetKeyColumn());
      afterKey = max.isPresent() ? max.getAsLong() : null;

      if (afterKey != null) {
        log.info("Resuming table {} after key {}", plan.targetTable(), afterKey);
      }
    }

    state.progress(plan.targetTable(), totalRows.get());
    auditRepository.updateProgress(jobId, plan.targetTable(), state.getTablesTotal() == null ? 0
      : state.getTablesTotal(), state.getTablesCompleted(), totalRows.get());
    AtomicLong lastAudit = new AtomicLong(System.nanoTime());

    AtomicReference<Long> lowerBound = new AtomicReference<>(afterKey);
    boolean retrySafe = plan.keyset() && targetWriter.supportsChunkReconciliation();
    int maxAttempts = retrySafe ? properties.getRetry().getMaxAttempts() : 1;

    if (!retrySafe && properties.getRetry().getMaxAttempts() > 1) {
      log.warn("Table {} has no reconcilable numeric key; chunk retries are disabled because "
        + "a repeated write could duplicate an ambiguous commit", plan.targetTable());
    }

    rowReader.forEachChunk(
      plan.sourceTable(),
      plan.sourceColumns(),
      plan.sourceKeyColumn(),
      afterKey,
      properties.getChunkSize(),
      chunk -> {
        verifyLock(lock);
        state.checkCancelled();
        Long chunkFrom = lowerBound.get();
        Long chunkTo = chunk.lastKey();
        AtomicInteger attempts = new AtomicInteger();
        int chunkAttempts = chunkTo == null ? 1 : maxAttempts;
        Long written = retryExecutor.execute("chunk of " + plan.targetTable(), chunkAttempts, () -> {
          if (attempts.getAndIncrement() > 0 && plan.keyset() && chunkTo != null
            && targetWriter.supportsChunkReconciliation()) {
            OptionalLong existing = targetWriter.countKeysBetween(
              plan.targetTable(), plan.targetKeyColumn(), chunkFrom, chunkTo);

            if (existing.isPresent()) {
              if (existing.getAsLong() == chunk.rows().size()) {
                return (long) chunk.rows().size();
              }

              if (existing.getAsLong() != 0) {
                throw new MigrationException("Retry of chunk for table '" + plan.targetTable()
                  + "' found " + existing.getAsLong() + " rows in the target instead of 0 or "
                  + chunk.rows().size());
              }
            }
          }

          return targetTransactionTemplate.execute(status -> targetWriter.write(plan, chunk.rows()));
        });
        long copied = written == null ? 0L : written;

        if (copied != chunk.rows().size()) {
          throw new MigrationException("COPY into '" + plan.targetTable() + "' wrote " + copied
            + " rows instead of " + chunk.rows().size());
        }

        lowerBound.set(chunkTo);
        long tableTotal = tableRows.addAndGet(chunk.rows().size());
        long overall = totalRows.get() + tableTotal;
        state.progress(plan.targetTable(), overall);
        updateAuditProgress(jobId, plan, state, overall, lastAudit);
      });

    long loaded = tableRows.get();
    totalRows.addAndGet(loaded);
    long duration = System.currentTimeMillis() - started;
    log.info("Table {} loaded: {} rows in {} ms", plan.targetTable(), loaded, duration);

    return TableReport.succeeded(plan.targetTable(), loaded, duration);
  }

  private void updateAuditProgress(
    String jobId,
    TablePlan plan,
    MigrationJobState state,
    long overall,
    AtomicLong lastAudit) {
    long now = System.nanoTime();
    long previous = lastAudit.get();

    if (now - previous < PROGRESS_INTERVAL_NANOS || !lastAudit.compareAndSet(previous, now)) {
      return;
    }

    auditRepository.updateProgress(jobId, plan.targetTable(),
      state.getTablesTotal() == null ? 0 : state.getTablesTotal(),
      state.getTablesCompleted(), overall);
  }

  private List<String> validateTargetState(List<TablePlan> plans) {
    boolean truncate = properties.isTruncateBeforeLoad();
    boolean resume = properties.isResumeEnabled();

    if (truncate && resume) {
      throw new MigrationConfigurationException(
        "truncate-before-load and resume-enabled cannot be enabled at the same time");
    }

    if (truncate) {
      return List.of();
    }

    List<String> reloadTables = new ArrayList<>();

    for (TablePlan plan : plans) {
      boolean empty = targetWriter.isEmpty(plan.targetTable());

      if (!empty && !resume) {
        throw new MigrationConflictException("Target table '" + plan.targetTable()
          + "' is not empty. Enable truncate-before-load, enable resume-enabled "
          + "or clean the table manually.");
      }

      if (!empty && resume && !plan.keyset()) {
        if (properties.isReloadNonResumableTables()) {
          log.warn("Target table '{}' has no single numeric primary key and cannot be resumed; "
            + "it will be truncated and reloaded (reload-non-resumable-tables=true)",
            plan.targetTable());
          reloadTables.add(plan.targetTable());
        } else {
          throw new MigrationConflictException("Target table '" + plan.targetTable()
            + "' cannot be resumed because the source has no single numeric primary key; "
            + "set reload-non-resumable-tables=true to truncate and reload this table");
        }
      }
    }

    return reloadTables;
  }

  private void truncateTarget(List<TablePlan> plans) {
    List<String> tables = new ArrayList<>(plans.stream().map(TablePlan::targetTable).toList());
    java.util.Collections.reverse(tables);
    log.warn("Truncating target tables before load: {}", tables);
    targetWriter.truncate(tables);
  }

  private boolean validate(String jobId, List<TablePlan> plans, MigrationJobState state) {
    if (!properties.isValidateAfterLoad()) {
      auditRepository.recordValidationSkipped(jobId);

      return false;
    }

    state.phase("VALIDATING");
    state.checkCancelled();
    List<ValidationResult> results;

    try {
      results = validator.validate(plans);
    } catch (RuntimeException failure) {
      try {
        auditRepository.recordValidationFailure(jobId, failure.getMessage());
      } catch (RuntimeException auditFailure) {
        failure.addSuppressed(auditFailure);
        log.warn("Unable to store validation failure for migration job {}", jobId, auditFailure);
      }

      throw failure;
    }

    auditRepository.recordValidation(jobId, results);
    state.checkCancelled();
    List<ValidationResult> mismatches = results.stream().filter(result -> !result.matches()).toList();

    if (mismatches.isEmpty()) {
      log.info("Validation passed for {} tables", results.size());

      return true;
    }

    String details = mismatches.stream()
      .map(result -> result.table()
        + " rows source=" + result.sourceRows() + " target=" + result.targetRows()
        + (result.differences().isEmpty() ? "" : " differences=" + result.differences()))
      .reduce((left, right) -> left + "; " + right)
      .orElse("");

    if (properties.isFailOnValidationMismatch()) {
      throw new MigrationValidationException("Validation failed: " + details, results);
    }

    log.warn("Validation mismatches: {}", details);

    return false;
  }

  private void vacuum(List<TablePlan> plans, MigrationJobState state) {
    if (!properties.isVacuumAfterLoad()) {
      return;
    }

    state.phase("VACUUM");

    for (TablePlan plan : plans) {
      try {
        targetWriter.vacuum(plan.targetTable());
      } catch (UnsupportedOperationException exception) {
        throw new MigrationConfigurationException("vacuum-after-load=true is not supported by "
          + "the configured TargetWriter; disable it or use PostgresTargetWriter", exception);
      }
    }
  }

  private void verifyLock(TargetWriter.AdvisoryLock lock) {
    if (lock != null) {
      lock.verify();
    }
  }

  private TargetWriter.AdvisoryLock acquireLock() {
    if (!properties.getLock().isEnabled()) {
      return null;
    }

    TargetWriter.AdvisoryLock lock = targetWriter.tryLock(properties.getLock().getKey());

    if (lock == null) {
      throw new MigrationConflictException(
        "Another migration is already running (PostgreSQL advisory lock is held)");
    }

    return lock;
  }
}
