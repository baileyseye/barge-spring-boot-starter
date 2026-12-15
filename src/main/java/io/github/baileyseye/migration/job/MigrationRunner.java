package io.github.baileyseye.migration.job;

import io.github.baileyseye.migration.core.MigrationEngine;
import io.github.baileyseye.migration.core.exception.MigrationCancelledException;
import io.github.baileyseye.migration.core.exception.MigrationConflictException;
import io.github.baileyseye.migration.core.exception.MigrationJobNotFoundException;
import io.github.baileyseye.migration.core.model.JobStatus;
import io.github.baileyseye.migration.core.model.MigrationReport;
import io.github.baileyseye.migration.core.model.TablePlan;
import io.github.baileyseye.migration.metrics.MigrationMetrics;
import java.time.Duration;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.RejectedExecutionException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.task.TaskExecutor;

/**
 * Public entry point for starting migrations.
 *
 * <p>Three usage styles are supported:
 * <ul>
 *   <li>{@link #runAll()} and {@link #run(String)} for synchronous calls;</li>
 *   <li>{@link #runAsync()} and {@link #runAsync(String)} returning a job id;</li>
 *   <li>the optional run-on-startup listener or a controller in the host application.</li>
 * </ul>
 *
 * @since 0.1.0
 */
public class MigrationRunner {

  private static final Logger log = LoggerFactory.getLogger(MigrationRunner.class);
  private static final int MAX_FINISHED_JOBS = 100;

  private final MigrationEngine engine;
  private final MigrationAuditRepository auditRepository;
  private final TaskExecutor jobExecutor;
  private final MigrationMetrics metrics;
  private final Map<String, MigrationJobState> jobs = new ConcurrentHashMap<>();
  private final Set<MigrationJobState> activeJobs = ConcurrentHashMap.newKeySet();
  private final Object activeMonitor = new Object();

  public MigrationRunner(
    MigrationEngine engine,
    MigrationAuditRepository auditRepository,
    TaskExecutor jobExecutor,
    MigrationMetrics metrics) {
    this.engine = engine;
    this.auditRepository = auditRepository;
    this.jobExecutor = jobExecutor;
    this.metrics = metrics;
  }

  /**
   * Builds the migration plan for all eligible tables without reading rows or writing to the
   * target. Use it as a pre-window dry run for coverage and type validation.
   *
   * @since 1.0.0
   */
  public List<TablePlan> plan() {
    return engine.plan(null);
  }

  /**
   * Builds the migration plan for one table without reading rows or writing to the target.
   *
   * @since 1.0.0
   */
  public List<TablePlan> plan(String table) {
    return engine.plan(requireTable(table));
  }

  /** Runs a migration for all eligible tables and waits for completion. */
  public MigrationReport runAll() {
    return runInternal(null);
  }

  /** Runs a migration for a single table and waits for completion. */
  public MigrationReport run(String table) {
    return runInternal(requireTable(table));
  }

  /** Starts a migration for all eligible tables and returns its job id immediately. */
  public String runAsync() {
    return startAsync(null);
  }

  /** Starts a migration for one table and returns its job id immediately. */
  public String runAsync(String table) {
    return startAsync(requireTable(table));
  }

  /** Returns the current state of a job, reading the audit table when the job is not in memory. */
  public JobSnapshot getJob(String jobId) {
    MigrationJobState state = jobs.get(jobId);

    if (state != null) {
      return JobSnapshot.of(state);
    }

    return auditRepository.find(jobId)
      .map(JobSnapshot::of)
      .orElseThrow(() -> new MigrationJobNotFoundException(jobId));
  }

  /** Returns only the status of a job. */
  public JobStatus getStatus(String jobId) {
    return getJob(jobId).status();
  }

  /** Requests cancellation of a running job between chunks. */
  public JobSnapshot cancel(String jobId) {
    MigrationJobState state = jobs.get(jobId);

    if (state == null || state.isFinished()) {
      throw new MigrationJobNotFoundException(jobId);
    }

    state.requestCancel();

    return JobSnapshot.of(state);
  }

  /** Returns the audit history, newest first. */
  public List<JobSnapshot> listJobs(int limit) {
    return auditRepository.listRecent(limit).stream().map(JobSnapshot::of).toList();
  }

  /** Requests cancellation of every job currently submitted or running in this instance. */
  public void cancelActiveJobs() {
    activeJobs.forEach(MigrationJobState::requestCancel);
  }

  /**
   * Waits until no job is submitted or running in this instance.
   *
   * @return {@code true} when all jobs finished within the timeout
   */
  public boolean awaitActiveJobs(Duration timeout) {
    long timeoutNanos = timeout == null ? 0L : Math.max(timeout.toNanos(), 0L);
    long deadline = System.nanoTime() + timeoutNanos;

    synchronized (activeMonitor) {
      while (!activeJobs.isEmpty()) {
        long remaining = deadline - System.nanoTime();

        if (remaining <= 0) {
          return false;
        }

        try {
          activeMonitor.wait(remaining / 1_000_000L, (int) (remaining % 1_000_000L));
        } catch (InterruptedException exception) {
          Thread.currentThread().interrupt();

          return false;
        }
      }

      return true;
    }
  }

  private MigrationReport runInternal(String table) {
    MigrationJobState state = newJob(table);
    jobs.put(state.getJobId(), state);
    registerActive(state);

    try {
      auditRepository.create(state.getJobId(), state.getMode(), table);
      MigrationReport report = engine.migrate(state.getJobId(), table, state);
      state.complete();
      recordCompletion(state.getJobId(), report);
      metrics.success(report);

      return report;
    } catch (MigrationCancelledException exception) {
      state.cancel();
      recordCancellation(state.getJobId(), exception);
      metrics.cancelled();
      throw exception;
    } catch (RuntimeException exception) {
      state.fail(exception);
      recordFailure(state.getJobId(), exception);
      metrics.failure();
      throw exception;
    } finally {
      unregisterActive(state);
      cleanup();
    }
  }

  private String startAsync(String table) {
    MigrationJobState state = newJob(table);
    jobs.put(state.getJobId(), state);
    registerActive(state);

    try {
      auditRepository.create(state.getJobId(), state.getMode(), table);
      jobExecutor.execute(() -> executeAsync(state, table));

      return state.getJobId();
    } catch (RejectedExecutionException exception) {
      jobs.remove(state.getJobId());
      unregisterActive(state);
      MigrationConflictException conflict = new MigrationConflictException(
        "Migration executor queue is full; retry the job later when running jobs have finished",
        exception);
      state.fail(conflict);
      recordFailure(state.getJobId(), conflict);
      throw conflict;
    } catch (RuntimeException exception) {
      jobs.remove(state.getJobId());
      unregisterActive(state);
      state.fail(exception);
      recordFailure(state.getJobId(), exception);
      throw exception;
    }
  }

  private void executeAsync(MigrationJobState state, String table) {
    try {
      MigrationReport report = engine.migrate(state.getJobId(), table, state);
      state.complete();
      recordCompletion(state.getJobId(), report);
      metrics.success(report);
    } catch (MigrationCancelledException exception) {
      state.cancel();
      recordCancellation(state.getJobId(), exception);
      metrics.cancelled();
      log.warn("Migration job {} cancelled", state.getJobId());
    } catch (RuntimeException exception) {
      state.fail(exception);
      recordFailure(state.getJobId(), exception);
      metrics.failure();
      log.error("Migration job {} failed", state.getJobId(), exception);
    } finally {
      unregisterActive(state);
      cleanup();
    }
  }

  private void recordCompletion(String jobId, MigrationReport report) {
    try {
      auditRepository.complete(jobId, report);
    } catch (RuntimeException exception) {
      log.error("Migration job {} succeeded, but its audit record could not be completed", jobId,
        exception);
    }
  }

  private void recordFailure(String jobId, Throwable failure) {
    try {
      auditRepository.fail(jobId, failure.getMessage());
    } catch (RuntimeException auditFailure) {
      failure.addSuppressed(auditFailure);
      log.error("Unable to persist the failed status of migration job {}; "
        + "the in-memory state is already FAILED", jobId, auditFailure);
    }
  }

  private void recordCancellation(String jobId, RuntimeException failure) {
    try {
      auditRepository.cancel(jobId);
    } catch (RuntimeException auditFailure) {
      failure.addSuppressed(auditFailure);
      log.error("Unable to persist the cancelled status of migration job {}; "
        + "the in-memory state is already CANCELLED", jobId, auditFailure);
    }
  }

  private void registerActive(MigrationJobState state) {
    synchronized (activeMonitor) {
      activeJobs.add(state);
    }
  }

  private void unregisterActive(MigrationJobState state) {
    if (activeJobs.remove(state)) {
      synchronized (activeMonitor) {
        activeMonitor.notifyAll();
      }
    }
  }

  private MigrationJobState newJob(String table) {
    return new MigrationJobState(UUID.randomUUID().toString(), "initial-load", table);
  }

  private String requireTable(String table) {
    if (table == null || table.isBlank()) {
      throw new IllegalArgumentException("Table name must not be empty");
    }

    return table.trim();
  }

  private void cleanup() {
    while (jobs.size() > MAX_FINISHED_JOBS) {
      String oldest = jobs.values().stream()
        .filter(MigrationJobState::isFinished)
        .min(Comparator.comparing(MigrationJobState::getStartedAt))
        .map(MigrationJobState::getJobId)
        .orElse(null);

      if (oldest == null) {
        return;
      }

      jobs.remove(oldest);
    }
  }
}
