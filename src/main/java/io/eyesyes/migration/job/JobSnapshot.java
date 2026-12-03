package io.eyesyes.migration.job;

import io.eyesyes.migration.core.model.JobStatus;
import java.time.Instant;

/** Point-in-time view of a migration job, used by the REST layer and programmatic callers. */
public record JobSnapshot(
  String jobId,
  String mode,
  JobStatus status,
  String phase,
  String requestedTable,
  String currentTable,
  Integer tablesTotal,
  int tablesCompleted,
  long rowsLoaded,
  String error,
  Instant startedAt,
  Instant finishedAt
) {

  public static JobSnapshot of(MigrationJobState state) {
    return new JobSnapshot(
      state.getJobId(), state.getMode(), state.getStatus(), state.getPhase(),
      state.getRequestedTable(), state.getCurrentTable(), state.getTablesTotal(),
      state.getTablesCompleted(), state.getRowsLoaded(), state.getError(),
      state.getStartedAt(), state.getFinishedAt());
  }

  public static JobSnapshot of(MigrationAuditRepository.AuditRecord record) {
    return new JobSnapshot(
      record.jobId(), record.mode(), record.status(), record.status() == JobStatus.RUNNING ? "RUNNING" : "FINISHED",
      record.requestedTable(), record.currentTable(), record.tablesTotal(), record.tablesCompleted(),
      record.rowsLoaded(), record.error(), record.startedAt(), record.finishedAt());
  }
}
