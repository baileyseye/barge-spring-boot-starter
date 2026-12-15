package io.github.baileyseye.migration.job;

import io.github.baileyseye.migration.config.BargeMigrationProperties;
import io.github.baileyseye.migration.core.exception.TargetAccessException;
import io.github.baileyseye.migration.core.model.JobStatus;
import io.github.baileyseye.migration.core.model.MigrationReport;
import io.github.baileyseye.migration.core.model.TableReport;
import io.github.baileyseye.migration.core.model.ValidationResult;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;

/** Durable job registry stored in the PostgreSQL target database. */
public class MigrationAuditRepository {

  private static final Logger log = LoggerFactory.getLogger(MigrationAuditRepository.class);
  private static final int SCHEMA_VERSION = 3;
  private static final int MAX_AUDIT_ERROR_LENGTH = 4_000;
  private static final int MAX_AUDIT_TEXT_LENGTH = 4_000;
  private static final java.util.regex.Pattern COPY_VALUE = java.util.regex.Pattern.compile(
    "(?m)(COPY\\s+[^\\n]*, line \\d+, column [^:]+: ).*$");

  private final JdbcTemplate jdbcTemplate;
  private final BargeMigrationProperties properties;
  private volatile boolean tableReady;

  public MigrationAuditRepository(JdbcTemplate jdbcTemplate, BargeMigrationProperties properties) {
    this.jdbcTemplate = jdbcTemplate;
    this.properties = properties;
  }

  /** Creates the audit table if it does not exist. Idempotent and safe to call concurrently. */
  public synchronized void ensureTable() {
    if (tableReady) {
      return;
    }

    String table = qualifiedTable(tableName());
    String tableDetails = qualifiedTable(tableDetailsName());
    String schemaTable = qualifiedTable(schemaTableName());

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
        + "validated BOOLEAN,"
        + "source_scn BIGINT,"
        + "validation_summary TEXT,"
        + "skipped_objects TEXT,"
        + "started_at TIMESTAMP WITH TIME ZONE NOT NULL,"
        + "finished_at TIMESTAMP WITH TIME ZONE,"
        + "updated_at TIMESTAMP WITH TIME ZONE NOT NULL"
        + ")");
      jdbcTemplate.execute("CREATE TABLE IF NOT EXISTS " + tableDetails + " ("
        + "job_id VARCHAR(64) NOT NULL,"
        + "table_name VARCHAR(255) NOT NULL,"
        + "source_table VARCHAR(255),"
        + "rows_loaded BIGINT NOT NULL DEFAULT 0,"
        + "duration_ms BIGINT NOT NULL DEFAULT 0,"
        + "status VARCHAR(32) NOT NULL,"
        + "validated BOOLEAN,"
        + "validation_details TEXT,"
        + "error_message TEXT,"
        + "updated_at TIMESTAMP WITH TIME ZONE NOT NULL,"
        + "PRIMARY KEY (job_id, table_name)"
        + ")");
      jdbcTemplate.execute("CREATE TABLE IF NOT EXISTS " + schemaTable + " ("
        + "id SMALLINT PRIMARY KEY,"
        + "version INTEGER NOT NULL"
        + ")");

      int version = readSchemaVersion(schemaTable);

      if (version > SCHEMA_VERSION) {
        throw new TargetAccessException("Migration audit schema version " + version
          + " is newer than this starter supports (" + SCHEMA_VERSION + ")");
      }

      if (version < SCHEMA_VERSION) {
        ensureColumns(table);
        writeSchemaVersion(schemaTable);
      }

      jdbcTemplate.execute("CREATE INDEX IF NOT EXISTS " + quote(statusIndexName()) + " ON "
        + table + " (status)");
      tableReady = true;
    } catch (DataAccessException exception) {
      throw new TargetAccessException("Unable to create the migration audit table '" + table + "'", exception);
    }
  }

  /**
   * Idempotent forward-only schema upgrades. New columns are added with
   * {@code ALTER TABLE ... ADD COLUMN IF NOT EXISTS}, so an audit table created by an older starter
   * version remains usable.
   */
  private void ensureColumns(String table) {
    addColumn(table, "mode", "VARCHAR(32) NOT NULL DEFAULT 'initial-load'");
    addColumn(table, "status", "VARCHAR(32) NOT NULL DEFAULT 'RUNNING'");
    addColumn(table, "requested_table", "VARCHAR(255)");
    addColumn(table, "current_table", "VARCHAR(255)");
    addColumn(table, "tables_total", "INTEGER");
    addColumn(table, "tables_completed", "INTEGER NOT NULL DEFAULT 0");
    addColumn(table, "rows_loaded", "BIGINT NOT NULL DEFAULT 0");
    addColumn(table, "error_message", "TEXT");
    addColumn(table, "validated", "BOOLEAN");
    addColumn(table, "source_scn", "BIGINT");
    addColumn(table, "validation_summary", "TEXT");
    addColumn(table, "skipped_objects", "TEXT");
    addColumn(table, "started_at", "TIMESTAMP WITH TIME ZONE NOT NULL DEFAULT now()");
    addColumn(table, "finished_at", "TIMESTAMP WITH TIME ZONE");
    addColumn(table, "updated_at", "TIMESTAMP WITH TIME ZONE NOT NULL DEFAULT now()");
  }

  private void addColumn(String table, String column, String definition) {
    jdbcTemplate.execute("ALTER TABLE " + table + " ADD COLUMN IF NOT EXISTS " + column + " " + definition);
  }

  private int readSchemaVersion(String schemaTable) {
    List<Integer> versions = jdbcTemplate.query(
      "SELECT version FROM " + schemaTable + " WHERE id = 1",
      (resultSet, rowNumber) -> resultSet.getInt("version"));

    return versions.isEmpty() ? 0 : versions.get(0);
  }

  private void writeSchemaVersion(String schemaTable) {
    jdbcTemplate.update("INSERT INTO " + schemaTable
      + " (id, version) VALUES (1, ?) ON CONFLICT (id) DO UPDATE SET version = EXCLUDED.version",
      SCHEMA_VERSION);
  }

  /**
   * Marks RUNNING jobs whose last progress update is older than {@code staleAfter} as FAILED.
   * Called at startup so a job left behind by a crashed process no longer looks active.
   *
   * @return number of rows updated
   * @since 0.4.0
   */
  public int recoverStaleJobs(Duration staleAfter) {
    ensureTable();

    Instant now = Instant.now();
    Instant threshold = now.minus(staleAfter);

    try {
      int updated = jdbcTemplate.update(
        "UPDATE " + qualifiedTable()
          + " SET status = ?, error_message = COALESCE(error_message, ?),"
          + " finished_at = COALESCE(finished_at, ?), updated_at = ?"
          + " WHERE status = ? AND updated_at < ?",
        JobStatus.FAILED.name(), "stale: no progress since " + threshold,
        Timestamp.from(now), Timestamp.from(now), JobStatus.RUNNING.name(),
        Timestamp.from(threshold));

      if (updated > 0) {
        log.warn("Marked {} stale RUNNING migration job(s) as FAILED", updated);
      }

      return updated;
    } catch (DataAccessException exception) {
      throw new TargetAccessException("Unable to recover stale migration job records", exception);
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
    long rowsLoaded) {
    ensureTable();

    try {
      jdbcTemplate.update(
        "UPDATE " + qualifiedTable()
          + " SET current_table = ?, tables_total = GREATEST(tables_total, ?),"
          + " tables_completed = GREATEST(tables_completed, ?),"
          + " rows_loaded = GREATEST(rows_loaded, ?), updated_at = ? WHERE job_id = ?",
        currentTable, tablesTotal, tablesCompleted, rowsLoaded, Timestamp.from(Instant.now()), jobId);
    } catch (DataAccessException exception) {
      throw new TargetAccessException("Unable to update the migration job record " + jobId, exception);
    }
  }

  /**
   * Refreshes the job heartbeat so long-running phases are not considered stale.
   *
   * @since 1.0.0
   */
  public void touch(String jobId) {
    ensureTable();

    try {
      jdbcTemplate.update(
        "UPDATE " + qualifiedTable() + " SET updated_at = ? WHERE job_id = ? AND status = ?",
        Timestamp.from(Instant.now()), jobId, JobStatus.RUNNING.name());
    } catch (DataAccessException exception) {
      throw new TargetAccessException("Unable to touch the migration job record " + jobId,
        exception);
    }
  }

  /** Records the Oracle snapshot SCN captured at the beginning of the job. */
  public void recordSourceScn(String jobId, Long scn) {
    ensureTable();

    try {
      jdbcTemplate.update(
        "UPDATE " + qualifiedTable() + " SET source_scn = ?, updated_at = ? WHERE job_id = ?",
        scn, Timestamp.from(Instant.now()), jobId);
    } catch (DataAccessException exception) {
      throw new TargetAccessException("Unable to store the source SCN for migration job "
        + jobId, exception);
    }
  }

  /**
   * Stores planning warnings about skipped tables/columns/target-only fields.
   *
   * @since 1.0.0
   */
  public void recordSkippedObjects(String jobId, List<String> skippedObjects) {
    ensureTable();

    try {
      jdbcTemplate.update(
        "UPDATE " + qualifiedTable() + " SET skipped_objects = ?, updated_at = ? WHERE job_id = ?",
        limitText(skippedObjects == null ? null : String.join("\n", skippedObjects)),
        Timestamp.from(Instant.now()), jobId);
    } catch (DataAccessException exception) {
      throw new TargetAccessException("Unable to store skipped objects for migration job "
        + jobId, exception);
    }
  }

  /**
   * Records a successfully loaded table.
   *
   * @since 1.0.0
   */
  public void recordTable(String jobId, String sourceTable, TableReport report) {
    ensureTable();

    Instant now = Instant.now();

    try {
      jdbcTemplate.update(
        "INSERT INTO " + qualifiedTable(tableDetailsName())
          + " (job_id, table_name, source_table, rows_loaded, duration_ms, status,"
          + " error_message, updated_at) VALUES (?, ?, ?, ?, ?, ?, ?, ?)"
          + " ON CONFLICT (job_id, table_name) DO UPDATE SET"
          + " source_table = EXCLUDED.source_table, rows_loaded = EXCLUDED.rows_loaded,"
          + " duration_ms = EXCLUDED.duration_ms, status = EXCLUDED.status,"
          + " error_message = EXCLUDED.error_message, updated_at = EXCLUDED.updated_at",
        jobId, report.table(), sourceTable, report.rowsLoaded(), report.durationMillis(),
        report.status(), report.error(), Timestamp.from(now));
    } catch (DataAccessException exception) {
      throw new TargetAccessException("Unable to store table audit for '" + report.table()
        + "' in migration job " + jobId, exception);
    }
  }

  /**
   * Records a table whose load failed before a TableReport could be completed.
   *
   * @since 1.0.0
   */
  public void recordTableFailure(
    String jobId,
    String sourceTable,
    String targetTable,
    long durationMillis,
    String error) {
    ensureTable();

    try {
      jdbcTemplate.update(
        "INSERT INTO " + qualifiedTable(tableDetailsName())
          + " (job_id, table_name, source_table, rows_loaded, duration_ms, status,"
          + " error_message, updated_at) VALUES (?, ?, ?, 0, ?, ?, ?, ?)"
          + " ON CONFLICT (job_id, table_name) DO UPDATE SET"
          + " source_table = EXCLUDED.source_table, status = EXCLUDED.status,"
          + " error_message = EXCLUDED.error_message, updated_at = EXCLUDED.updated_at",
        jobId, targetTable, sourceTable, durationMillis, "FAILED", sanitizeError(error),
        Timestamp.from(Instant.now()));
    } catch (DataAccessException exception) {
      throw new TargetAccessException("Unable to store failed table audit for '" + targetTable
        + "' in migration job " + jobId, exception);
    }
  }

  /**
   * Persists per-table validation results and the job-level validation summary.
   *
   * @since 1.0.0
   */
  public void recordValidation(String jobId, List<ValidationResult> results) {
    ensureTable();

    List<String> summaryParts = new ArrayList<>();
    int mismatches = 0;

    try {
      for (ValidationResult result : results) {
        String details = result.differences().isEmpty()
          ? "OK" : String.join("; ", result.differences());
        String limitedDetails = limitText(sanitizeError(details));

        jdbcTemplate.update(
          "UPDATE " + qualifiedTable(tableDetailsName())
            + " SET validated = ?, validation_details = ?, updated_at = ?"
            + " WHERE job_id = ? AND table_name = ?",
          result.matches(), limitedDetails, Timestamp.from(Instant.now()), jobId, result.table());

        if (!result.matches()) {
          mismatches++;
          summaryParts.add(result.table() + ": " + details);
        }
      }

      String summary = mismatches == 0
        ? "PASSED tables=" + results.size()
        : "FAILED mismatches=" + mismatches + " " + String.join("; ", summaryParts);

      jdbcTemplate.update(
        "UPDATE " + qualifiedTable()
          + " SET validated = ?, validation_summary = ?, updated_at = ? WHERE job_id = ?",
        mismatches == 0, limitText(snippet(summary)), Timestamp.from(Instant.now()), jobId);
    } catch (DataAccessException exception) {
      throw new TargetAccessException("Unable to store validation audit for migration job "
        + jobId, exception);
    }
  }

  /**
   * Marks validation as skipped by configuration.
   *
   * @since 1.0.0
   */
  public void recordValidationSkipped(String jobId) {
    ensureTable();

    try {
      jdbcTemplate.update(
        "UPDATE " + qualifiedTable()
          + " SET validated = FALSE, validation_summary = ?, updated_at = ? WHERE job_id = ?",
        "SKIPPED (validate-after-load=false)", Timestamp.from(Instant.now()), jobId);
    } catch (DataAccessException exception) {
      throw new TargetAccessException("Unable to store validation skip for migration job "
        + jobId, exception);
    }
  }

  /**
   * Records a validation phase failure without masking the original exception.
   *
   * @since 1.0.0
   */
  public void recordValidationFailure(String jobId, String error) {
    ensureTable();

    try {
      jdbcTemplate.update(
        "UPDATE " + qualifiedTable()
          + " SET validated = FALSE, validation_summary = ?, updated_at = ? WHERE job_id = ?",
        limitText("ERROR: " + sanitizeError(error)), Timestamp.from(Instant.now()), jobId);
    } catch (DataAccessException exception) {
      throw new TargetAccessException("Unable to store validation failure for migration job "
        + jobId, exception);
    }
  }

  public void complete(String jobId, MigrationReport report) {
    ensureTable();

    try {
      jdbcTemplate.update(
        "UPDATE " + qualifiedTable()
          + " SET status = ?, validated = ?, current_table = NULL, tables_completed = ?,"
          + " rows_loaded = ?, finished_at = ?, updated_at = ? WHERE job_id = ?",
        JobStatus.SUCCEEDED.name(), report.validated(), report.tables().size(),
        report.rowsLoaded(), Timestamp.from(report.finishedAt()), Timestamp.from(Instant.now()),
        jobId);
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
        JobStatus.FAILED.name(), sanitizeError(error), Timestamp.from(Instant.now()),
        Timestamp.from(Instant.now()), jobId);
    } catch (DataAccessException exception) {
      throw new TargetAccessException("Unable to fail the migration job record " + jobId, exception);
    }
  }

  static String sanitizeError(String error) {
    if (error == null) {
      return null;
    }

    return snippet(COPY_VALUE.matcher(error).replaceAll("$1[redacted]"));
  }

  private static String snippet(String value) {
    if (value == null || value.length() <= MAX_AUDIT_ERROR_LENGTH) {
      return value;
    }

    return value.substring(0, MAX_AUDIT_ERROR_LENGTH) + "... [truncated]";
  }

  private static String limitText(String value) {
    if (value == null || value.length() <= MAX_AUDIT_TEXT_LENGTH) {
      return value;
    }

    return value.substring(0, MAX_AUDIT_TEXT_LENGTH) + "... [truncated]";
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
        resultSet.getObject("validated", Boolean.class),
        resultSet.getObject("source_scn", Long.class),
        resultSet.getString("validation_summary"),
        resultSet.getString("skipped_objects"),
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
        resultSet.getObject("validated", Boolean.class),
        resultSet.getObject("source_scn", Long.class),
        resultSet.getString("validation_summary"),
        resultSet.getString("skipped_objects"),
        instant(resultSet.getTimestamp("started_at")),
        instant(resultSet.getTimestamp("finished_at"))),
      Math.max(limit, 1));
  }

  private Instant instant(Timestamp timestamp) {
    return timestamp == null ? null : timestamp.toInstant();
  }

  private String tableName() {
    return properties.getAudit().getTableName().trim();
  }

  private String schemaTableName() {
    return tableName() + "_schema";
  }

  private String tableDetailsName() {
    return tableName() + "_table";
  }

  private String qualifiedTable() {
    return qualifiedTable(tableName());
  }

  private String qualifiedTable(String table) {
    String schema = properties.getTarget().getSchema();

    if (schema == null || schema.isBlank()) {
      return quote(table);
    }

    return quote(schema) + "." + quote(table);
  }

  /**
   * Derives a per-audit-table index name. The default table keeps the historical
   * {@code idx_migration_job_status} name; custom names get their own index instead of silently
   * reusing an index that belongs to another audit table in the same schema.
   */
  String statusIndexName() {
    String table = tableName();
    String safeTable = table.replaceAll("[^A-Za-z0-9_$]", "_");
    String candidate = "idx_" + safeTable + "_status";

    if (candidate.length() <= 63 && safeTable.equals(table)) {
      return candidate;
    }

    String hash = Integer.toHexString(table.hashCode());
    int prefixLength = 63 - "idx_".length() - hash.length() - "_status".length() - 1;
    String prefix = safeTable.substring(0, Math.min(safeTable.length(), prefixLength));

    return "idx_" + prefix + "_" + hash + "_status";
  }

  private String quote(String identifier) {
    return "\"" + identifier.replace("\"", "\"\"") + "\"";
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
    Boolean validated,
    Long sourceScn,
    String validationSummary,
    String skippedObjects,
    Instant startedAt,
    Instant finishedAt) {

    /** Source-compatible constructor without the 1.0 validation/skipped fields. */
    public AuditRecord(
      String jobId,
      String mode,
      JobStatus status,
      String requestedTable,
      String currentTable,
      Integer tablesTotal,
      int tablesCompleted,
      long rowsLoaded,
      String error,
      Boolean validated,
      Long sourceScn,
      Instant startedAt,
      Instant finishedAt) {
      this(jobId, mode, status, requestedTable, currentTable, tablesTotal, tablesCompleted,
        rowsLoaded, error, validated, sourceScn, null, null, startedAt, finishedAt);
    }
  }
}
