package io.eyesyes.migration.job;

import io.eyesyes.migration.config.EyesYesMigrationProperties;
import io.eyesyes.migration.core.exception.TargetAccessException;
import io.eyesyes.migration.core.model.JobStatus;
import io.eyesyes.migration.core.model.MigrationReport;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;

/** Durable job registry stored in the PostgreSQL target database. */
public class MigrationAuditRepository {

  private static final String TABLE = "eyesyes_migration_job";

  private final JdbcTemplate jdbcTemplate;
  private final EyesYesMigrationProperties properties;
  private volatile boolean tableReady;

  public MigrationAuditRepository(JdbcTemplate jdbcTemplate, EyesYesMigrationProperties properties) {
    this.jdbcTemplate = jdbcTemplate;
    this.properties = properties;
  }

  /** Creates the audit table if it does not exist. Idempotent and safe to call concurrently. */
  public synchronized void ensureTable() {
    if (tableReady) {
      return;
    }

    String table = qualifiedTable();

    try {
      jdbcTemplate.execute("CREATE TABLE IF NOT EXISTS " + table + " ("
        + "job_id VARCHAR(64) PRIMARY KEY,"
        + "mode VARCHAR(32) NOT NULL,"
        + "status VARCHAR(32) NOT NULL,"
        + "requested_table VARCHAR(255),"
        + "current_table VARCHAR(255),"
        + "tables_total INTEGER,"
        + "tables_completed INTEGER NOT NULL DEFAULT 0,"
        + "rows_loaded BIGINT NOT NULL DEFAULT 0,"
        + "error_message TEXT,"
        + "started_at TIMESTAMP WITH TIME ZONE NOT NULL,"
        + "finished_at TIMESTAMP WITH TIME ZONE,"
        + "updated_at TIMESTAMP WITH TIME ZONE NOT NULL"
        + ")");
      jdbcTemplate.execute("CREATE INDEX IF NOT EXISTS idx_eyesyes_migration_job_status ON "
        + table + " (status)");
      tableReady = true;
    } catch (DataAccessException exception) {
      throw new TargetAccessException("Unable to create the migration audit table '" + table + "'", exception);
    }
  }

  public void create(String jobId, String mode, String requestedTable) {
    ensureTable();

    try {
      jdbcTemplate.update(
        "INSERT INTO " + qualifiedTable()
          + " (job_id, mode, status, requested_table, tables_completed, rows_loaded, started_at, updated_at)"
          + " VALUES (?, ?, ?, ?, 0, 0, ?, ?)",
        jobId, mode, JobStatus.RUNNING.name(), requestedTable,
        Timestamp.from(Instant.now()), Timestamp.from(Instant.now()));
    } catch (DataAccessException exception) {
      throw new TargetAccessException("Unable to create the migration job record " + jobId, exception);
    }
  }

  public void updateProgress(
    String jobId,
    String currentTable,
    int tablesTotal,
    int tablesCompleted,
    long rowsLoaded
  ) {
    ensureTable();

    try {
      jdbcTemplate.update(
        "UPDATE " + qualifiedTable()
          + " SET current_table = ?, tables_total = ?, tables_completed = ?, rows_loaded = ?,"
          + " updated_at = ? WHERE job_id = ?",
        currentTable, tablesTotal, tablesCompleted, rowsLoaded, Timestamp.from(Instant.now()), jobId);
    } catch (DataAccessException exception) {
      throw new TargetAccessException("Unable to update the migration job record " + jobId, exception);
    }
  }

  public void complete(String jobId, MigrationReport report) {
    ensureTable();

    try {
      jdbcTemplate.update(
        "UPDATE " + qualifiedTable()
          + " SET status = ?, current_table = NULL, tables_completed = ?, rows_loaded = ?,"
          + " finished_at = ?, updated_at = ? WHERE job_id = ?",
        JobStatus.SUCCEEDED.name(), report.tables().size(), report.rowsLoaded(),
        Timestamp.from(report.finishedAt()), Timestamp.from(Instant.now()), jobId);
    } catch (DataAccessException exception) {
      throw new TargetAccessException("Unable to complete the migration job record " + jobId, exception);
    }
  }

  public void fail(String jobId, String error) {
    ensureTable();

    try {
      jdbcTemplate.update(
        "UPDATE " + qualifiedTable()
          + " SET status = ?, error_message = ?, finished_at = ?, updated_at = ? WHERE job_id = ?",
        JobStatus.FAILED.name(), error, Timestamp.from(Instant.now()), Timestamp.from(Instant.now()), jobId);
    } catch (DataAccessException exception) {
      throw new TargetAccessException("Unable to fail the migration job record " + jobId, exception);
    }
  }

  public void cancel(String jobId) {
    ensureTable();

    try {
      jdbcTemplate.update(
        "UPDATE " + qualifiedTable()
          + " SET status = ?, finished_at = ?, updated_at = ? WHERE job_id = ?",
        JobStatus.CANCELLED.name(), Timestamp.from(Instant.now()), Timestamp.from(Instant.now()), jobId);
    } catch (DataAccessException exception) {
      throw new TargetAccessException("Unable to cancel the migration job record " + jobId, exception);
    }
  }

  public Optional<AuditRecord> find(String jobId) {
    ensureTable();

    List<AuditRecord> records = jdbcTemplate.query(
      "SELECT * FROM " + qualifiedTable() + " WHERE job_id = ?",
      (resultSet, rowNumber) -> new AuditRecord(
        resultSet.getString("job_id"),
        resultSet.getString("mode"),
        JobStatus.valueOf(resultSet.getString("status")),
        resultSet.getString("requested_table"),
        resultSet.getString("current_table"),
        resultSet.getObject("tables_total", Integer.class),
        resultSet.getInt("tables_completed"),
        resultSet.getLong("rows_loaded"),
        resultSet.getString("error_message"),
        instant(resultSet.getTimestamp("started_at")),
        instant(resultSet.getTimestamp("finished_at"))),
      jobId);

    return records.stream().findFirst();
  }

  public List<AuditRecord> listRecent(int limit) {
    ensureTable();

    return jdbcTemplate.query(
      "SELECT * FROM " + qualifiedTable() + " ORDER BY started_at DESC LIMIT ?",
      (resultSet, rowNumber) -> new AuditRecord(
        resultSet.getString("job_id"),
        resultSet.getString("mode"),
        JobStatus.valueOf(resultSet.getString("status")),
        resultSet.getString("requested_table"),
        resultSet.getString("current_table"),
        resultSet.getObject("tables_total", Integer.class),
        resultSet.getInt("tables_completed"),
        resultSet.getLong("rows_loaded"),
        resultSet.getString("error_message"),
        instant(resultSet.getTimestamp("started_at")),
        instant(resultSet.getTimestamp("finished_at"))),
      Math.max(limit, 1));
  }

  private Instant instant(Timestamp timestamp) {
    return timestamp == null ? null : timestamp.toInstant();
  }

  private String qualifiedTable() {
    String schema = properties.getTarget().getSchema();

    if (schema == null || schema.isBlank()) {
      return TABLE;
    }

    return "\"" + schema.replace("\"", "\"\"") + "\"." + TABLE;
  }

  /** Persisted job view. */
  public record AuditRecord(
    String jobId,
    String mode,
    JobStatus status,
    String requestedTable,
    String currentTable,
    Integer tablesTotal,
    int tablesCompleted,
    long rowsLoaded,
    String error,
    Instant startedAt,
    Instant finishedAt
  ) {
  }
}
