package io.github.baileyseye.migration.integration;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.github.baileyseye.migration.config.BargeMigrationProperties;
import io.github.baileyseye.migration.core.exception.TargetAccessException;
import io.github.baileyseye.migration.core.model.MigrationReport;
import io.github.baileyseye.migration.job.MigrationAuditRepository;
import java.util.List;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.Statement;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

@Tag("integration")
@Testcontainers(disabledWithoutDocker = true)
class AuditSchemaMigrationIT {

  @Container
  static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>(TestImages.POSTGRES);

  @BeforeEach
  void cleanTables() {
    new JdbcTemplate(dataSource()).execute(
      "DROP TABLE IF EXISTS migration_job, migration_job_table, migration_job_schema, "
        + "custom_migration_job, custom_migration_job_table, custom_migration_job_schema CASCADE");
  }

  @Test
  void addsMissingColumnsAndUpdatesSchemaVersion() throws Exception {
    DriverManagerDataSource dataSource = dataSource();
    JdbcTemplate jdbcTemplate = new JdbcTemplate(dataSource);

    jdbcTemplate.execute("CREATE TABLE migration_job ("
      + "job_id VARCHAR(64) PRIMARY KEY,"
      + "mode VARCHAR(32) NOT NULL,"
      + "status VARCHAR(32) NOT NULL,"
      + "requested_table VARCHAR(255),"
      + "current_table VARCHAR(255),"
      + "tables_total INTEGER,"
      + "tables_completed INTEGER NOT NULL DEFAULT 0,"
      + "rows_loaded BIGINT NOT NULL DEFAULT 0,"
      + "started_at TIMESTAMP WITH TIME ZONE NOT NULL,"
      + "finished_at TIMESTAMP WITH TIME ZONE,"
      + "updated_at TIMESTAMP WITH TIME ZONE NOT NULL"
      + ")");
    jdbcTemplate.execute("CREATE TABLE migration_job_schema ("
      + "id SMALLINT PRIMARY KEY, version INTEGER NOT NULL)");
    jdbcTemplate.update("INSERT INTO migration_job_schema (id, version) VALUES (1, 0)");

    BargeMigrationProperties properties = properties();
    new MigrationAuditRepository(jdbcTemplate, properties).ensureTable();

    assertThat(columnExists(dataSource, "migration_job", "error_message")).isTrue();
    assertThat(columnExists(dataSource, "migration_job", "validated")).isTrue();
    assertThat(columnExists(dataSource, "migration_job", "source_scn")).isTrue();
    assertThat(columnExists(dataSource, "migration_job", "validation_summary")).isTrue();
    assertThat(columnExists(dataSource, "migration_job", "skipped_objects")).isTrue();
    assertThat(columnExists(dataSource, "migration_job_table", "validation_details")).isTrue();
    assertThat(jdbcTemplate.queryForObject(
      "SELECT version FROM migration_job_schema WHERE id = 1", Integer.class)).isEqualTo(3);
  }

  @Test
  void persistsPerTableValidationSkippedObjectsAndHeartbeat() {
    JdbcTemplate jdbcTemplate = new JdbcTemplate(dataSource());
    MigrationAuditRepository repository = new MigrationAuditRepository(jdbcTemplate, properties());
    repository.ensureTable();
    repository.create("job-2", "initial-load", null);
    repository.recordSkippedObjects("job-2", List.of("source column SRC.OLD -> no target column"));
    repository.recordTable("job-2", "SRC_USERS",
      new io.github.baileyseye.migration.core.model.TableReport("users", 10, 123, "SUCCEEDED", null));
    repository.recordValidation("job-2", List.of(
      new io.github.baileyseye.migration.core.model.ValidationResult("users", 10, 10, List.of())));
    repository.complete("job-2", new MigrationReport(
      "job-2", "initial-load", "SUCCEEDED", Instant.now(), Instant.now(), 10, true,
      List.of(), null));

    MigrationAuditRepository.AuditRecord record = repository.find("job-2").orElseThrow();
    assertThat(record.validated()).isTrue();
    assertThat(record.validationSummary()).contains("PASSED");
    assertThat(record.skippedObjects()).contains("SRC.OLD");

    assertThat(jdbcTemplate.queryForObject(
      "SELECT rows_loaded FROM migration_job_table WHERE job_id = 'job-2' AND table_name = 'users'",
      Long.class)).isEqualTo(10L);
    assertThat(jdbcTemplate.queryForObject(
      "SELECT validated FROM migration_job_table WHERE job_id = 'job-2' AND table_name = 'users'",
      Boolean.class)).isTrue();
    assertThat(jdbcTemplate.queryForObject(
      "SELECT validation_details FROM migration_job_table"
        + " WHERE job_id = 'job-2' AND table_name = 'users'",
      String.class)).isEqualTo("OK");

    repository.create("job-touch", "initial-load", null);
    Instant old = Instant.now().minus(Duration.ofHours(2));
    jdbcTemplate.update("UPDATE migration_job SET updated_at = ? WHERE job_id = 'job-touch'",
      Timestamp.from(old));
    repository.touch("job-touch");
    Instant touched = jdbcTemplate.queryForObject(
      "SELECT updated_at FROM migration_job WHERE job_id = 'job-touch'", Timestamp.class).toInstant();
    assertThat(touched).isAfter(old);
  }

  @Test
  void recordsFailedValidationDetails() {
    JdbcTemplate jdbcTemplate = new JdbcTemplate(dataSource());
    MigrationAuditRepository repository = new MigrationAuditRepository(jdbcTemplate, properties());
    repository.ensureTable();
    repository.create("job-3", "initial-load", null);
    repository.recordTable("job-3", "SRC_USERS",
      new io.github.baileyseye.migration.core.model.TableReport("users", 10, 123, "SUCCEEDED", null));
    repository.recordValidation("job-3", List.of(
      new io.github.baileyseye.migration.core.model.ValidationResult(
        "users", 10, 9, List.of("rows source=10 target=9"))));

    MigrationAuditRepository.AuditRecord record = repository.find("job-3").orElseThrow();
    assertThat(record.validated()).isFalse();
    assertThat(record.validationSummary()).contains("FAILED").contains("users");
    assertThat(jdbcTemplate.queryForObject(
      "SELECT validation_details FROM migration_job_table"
        + " WHERE job_id = 'job-3' AND table_name = 'users'",
      String.class)).contains("rows source=10 target=9");
  }

  @Test
  void persistsValidationOutcomeAndSourceScn() {
    JdbcTemplate jdbcTemplate = new JdbcTemplate(dataSource());
    MigrationAuditRepository repository = new MigrationAuditRepository(jdbcTemplate, properties());
    repository.ensureTable();
    repository.create("job-1", "initial-load", null);
    repository.recordSourceScn("job-1", 123456789L);
    repository.complete("job-1", new MigrationReport(
      "job-1", "initial-load", "SUCCEEDED", Instant.now(), Instant.now(), 10, true,
      List.of(), null));

    MigrationAuditRepository.AuditRecord record = repository.find("job-1").orElseThrow();

    assertThat(record.validated()).isTrue();
    assertThat(record.sourceScn()).isEqualTo(123456789L);
  }

  @Test
  void createsAuditTablesWithConfiguredName() {
    BargeMigrationProperties properties = properties();
    properties.getAudit().setTableName("custom_migration_job");
    JdbcTemplate jdbcTemplate = new JdbcTemplate(dataSource());

    new MigrationAuditRepository(jdbcTemplate, properties).ensureTable();

    assertThat(tableExists(jdbcTemplate, "custom_migration_job")).isTrue();
    assertThat(tableExists(jdbcTemplate, "custom_migration_job_schema")).isTrue();
  }

  @Test
  void refusesNewerAuditSchemaVersion() {
    DriverManagerDataSource dataSource = dataSource();
    JdbcTemplate jdbcTemplate = new JdbcTemplate(dataSource);
    jdbcTemplate.execute("CREATE TABLE migration_job (job_id VARCHAR(64) PRIMARY KEY)");
    jdbcTemplate.execute("CREATE TABLE migration_job_schema ("
      + "id SMALLINT PRIMARY KEY, version INTEGER NOT NULL)");
    jdbcTemplate.update("INSERT INTO migration_job_schema (id, version) VALUES (1, 99)");

    assertThatThrownBy(() -> new MigrationAuditRepository(jdbcTemplate, properties()).ensureTable())
      .isInstanceOf(TargetAccessException.class)
      .hasMessageContaining("newer");
  }

  @Test
  void keepsProgressMonotonic() {
    JdbcTemplate jdbcTemplate = new JdbcTemplate(dataSource());
    MigrationAuditRepository repository = new MigrationAuditRepository(jdbcTemplate, properties());
    repository.ensureTable();
    repository.create("job-1", "initial-load", null);
    repository.updateProgress("job-1", "users", 2, 0, 100);
    repository.updateProgress("job-1", "users", 2, 0, 50);
    repository.updateProgress("job-1", "users", 2, 1, 120);
    repository.updateProgress("job-1", "users", 2, 0, 110);

    MigrationAuditRepository.AuditRecord record = repository.find("job-1").orElseThrow();

    assertThat(record.rowsLoaded()).isEqualTo(120);
    assertThat(record.tablesCompleted()).isEqualTo(1);
  }

  @Test
  void marksOnlyStaleRunningJobsAsFailed() {
    JdbcTemplate jdbcTemplate = new JdbcTemplate(dataSource());
    MigrationAuditRepository repository = new MigrationAuditRepository(jdbcTemplate, properties());
    repository.ensureTable();
    Instant now = Instant.now();
    insertJob(jdbcTemplate, "stale", now.minus(Duration.ofHours(2)));
    insertJob(jdbcTemplate, "active", now);

    int updated = repository.recoverStaleJobs(Duration.ofHours(1));

    assertThat(updated).isEqualTo(1);
    assertThat(status(jdbcTemplate, "stale")).isEqualTo("FAILED");
    assertThat(status(jdbcTemplate, "active")).isEqualTo("RUNNING");
  }

  private void insertJob(JdbcTemplate jdbcTemplate, String jobId, Instant updatedAt) {
    jdbcTemplate.update(
      "INSERT INTO migration_job (job_id, mode, status, tables_completed, rows_loaded,"
        + " started_at, updated_at) VALUES (?, 'initial-load', 'RUNNING', 0, 0, ?, ?)",
      jobId, Timestamp.from(updatedAt), Timestamp.from(updatedAt));
  }

  private String status(JdbcTemplate jdbcTemplate, String jobId) {
    return jdbcTemplate.queryForObject(
      "SELECT status FROM migration_job WHERE job_id = ?", String.class, jobId);
  }

  private BargeMigrationProperties properties() {
    BargeMigrationProperties properties = new BargeMigrationProperties();
    properties.afterPropertiesSet();

    return properties;
  }

  private DriverManagerDataSource dataSource() {
    return new DriverManagerDataSource(
      POSTGRES.getJdbcUrl(), POSTGRES.getUsername(), POSTGRES.getPassword());
  }

  private boolean tableExists(JdbcTemplate jdbcTemplate, String table) {
    Integer count = jdbcTemplate.queryForObject(
      "SELECT COUNT(*) FROM information_schema.tables"
        + " WHERE table_schema = current_schema() AND table_name = ?",
      Integer.class, table);

    return count != null && count > 0;
  }

  private boolean columnExists(
    DriverManagerDataSource dataSource,
    String table,
    String column) throws Exception {
    try (
      Connection connection = dataSource.getConnection();
      Statement statement = connection.createStatement();
      ResultSet resultSet = statement.executeQuery(
        "SELECT column_name FROM information_schema.columns"
          + " WHERE table_name = '" + table + "' AND column_name = '" + column + "'")) {
      return resultSet.next();
    }
  }
}
