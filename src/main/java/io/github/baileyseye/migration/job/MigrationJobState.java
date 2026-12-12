package io.github.baileyseye.migration.job;

import io.github.baileyseye.migration.core.exception.MigrationCancelledException;
import io.github.baileyseye.migration.core.model.JobStatus;
import java.time.Instant;
import java.util.concurrent.atomic.AtomicBoolean;

/** Mutable in-process state of one migration job. The audit table is the durable copy. */
public class MigrationJobState {

  private final String jobId;
  private final String mode;
  private final String requestedTable;
  private final Instant startedAt;
  private final AtomicBoolean cancelRequested = new AtomicBoolean();

  private volatile JobStatus status = JobStatus.RUNNING;
  private volatile String phase = "STARTING";
  private volatile String currentTable;
  private volatile Integer tablesTotal;
  private volatile int tablesCompleted;
  private volatile long rowsLoaded;
  private volatile String error;
  private volatile Instant finishedAt;

  public MigrationJobState(String jobId, String mode, String requestedTable) {
    this.jobId = jobId;
    this.mode = mode;
    this.requestedTable = requestedTable;
    this.startedAt = Instant.now();
  }

  public String getJobId() {
    return jobId;
  }

  public String getMode() {
    return mode;
  }

  public String getRequestedTable() {
    return requestedTable;
  }

  public Instant getStartedAt() {
    return startedAt;
  }

  public JobStatus getStatus() {
    return status;
  }

  public String getPhase() {
    return phase;
  }

  public String getCurrentTable() {
    return currentTable;
  }

  public Integer getTablesTotal() {
    return tablesTotal;
  }

  public int getTablesCompleted() {
    return tablesCompleted;
  }

  public long getRowsLoaded() {
    return rowsLoaded;
  }

  public String getError() {
    return error;
  }

  public Instant getFinishedAt() {
    return finishedAt;
  }

  public boolean isFinished() {
    return status != JobStatus.RUNNING;
  }

  public void phase(String phase) {
    this.phase = phase;
  }

  public void tablesTotal(int total) {
    this.tablesTotal = total;
  }

  public synchronized void progress(String table, long rowsLoaded) {
    this.currentTable = table;
    this.rowsLoaded = Math.max(this.rowsLoaded, rowsLoaded);
  }

  public synchronized void tableCompleted() {
    this.tablesCompleted++;
  }

  public void requestCancel() {
    cancelRequested.set(true);
    phase = "CANCELLING";
  }

  public void checkCancelled() {
    if (cancelRequested.get()) {
      throw new MigrationCancelledException("Migration job " + jobId + " was cancelled");
    }
  }

  public synchronized void complete() {
    this.finishedAt = Instant.now();
    this.status = JobStatus.SUCCEEDED;
    this.phase = "FINISHED";
  }

  public synchronized void fail(Throwable throwable) {
    this.error = throwable.getMessage();
    this.finishedAt = Instant.now();
    this.status = JobStatus.FAILED;
    this.phase = "FAILED";
  }

  public synchronized void cancel() {
    this.finishedAt = Instant.now();
    this.status = JobStatus.CANCELLED;
    this.phase = "CANCELLED";
  }
}
