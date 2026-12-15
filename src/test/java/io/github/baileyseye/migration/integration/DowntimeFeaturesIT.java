package io.github.baileyseye.migration.integration;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.github.baileyseye.migration.config.BargeMigrationAutoConfiguration;
import io.github.baileyseye.migration.core.exception.MigrationConfigurationException;
import io.github.baileyseye.migration.core.exception.MigrationConflictException;
import io.github.baileyseye.migration.core.exception.MigrationValidationException;
import io.github.baileyseye.migration.core.model.MigrationReport;
import io.github.baileyseye.migration.job.MigrationRunner;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.Statement;
import java.time.Duration;
import java.util.HashMap;
import java.util.Map;
import javax.sql.DataSource;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.core.env.MapPropertySource;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.oracle.OracleContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

/** Downtime-focused features: scripts, mapping, parallel ranges and sequence validation. */
@Tag("integration")
@Testcontainers(disabledWithoutDocker = true)
class DowntimeFeaturesIT {

  private static final int BULK_ROWS = 20_000;
  private static final int USER_ROWS = 50;
  private static final int SCOPED_ROWS = 10;

  @Container
  static final OracleContainer ORACLE = new OracleContainer(TestImages.ORACLE)
    .withStartupTimeout(Duration.ofMinutes(5));

  @Container
  static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>(TestImages.POSTGRES);

  @BeforeAll
  static void prepareSchemas() throws Exception {
    try (
      Connection connection = DriverManager.getConnection(
        ORACLE.getJdbcUrl(), ORACLE.getUsername(), ORACLE.getPassword());
      Statement statement = connection.createStatement()) {
      statement.execute("CREATE TABLE legacy_users ("
        + "id NUMBER(10) PRIMARY KEY, legacy_name VARCHAR2(100))");
      statement.execute("INSERT INTO legacy_users (id, legacy_name) "
        + "SELECT LEVEL, 'user' || LEVEL FROM dual CONNECT BY LEVEL <= " + USER_ROWS);
      statement.execute("CREATE TABLE legacy_bulk ("
        + "id NUMBER(10) PRIMARY KEY, value VARCHAR2(50))");
      statement.execute("INSERT INTO legacy_bulk (id, value) "
        + "SELECT LEVEL, 'v' || LEVEL FROM dual CONNECT BY LEVEL <= " + BULK_ROWS);
      statement.execute("CREATE TABLE legacy_scoped ("
        + "id NUMBER(10) PRIMARY KEY, value VARCHAR2(50))");
      statement.execute("INSERT INTO legacy_scoped (id, value) "
        + "SELECT LEVEL, 's' || LEVEL FROM dual CONNECT BY LEVEL <= " + SCOPED_ROWS);
      statement.execute("CREATE TABLE legacy_lobs ("
        + "id NUMBER(10) PRIMARY KEY, c CLOB, b BLOB)");
      statement.execute("INSERT INTO legacy_lobs VALUES "
        + "(1, TO_CLOB('alpha'), HEXTORAW('00AA'))");
      statement.execute("INSERT INTO legacy_lobs VALUES "
        + "(2, TO_CLOB('beta'), HEXTORAW('00BB'))");
      statement.execute("INSERT INTO legacy_lobs VALUES "
        + "(3, TO_CLOB('gamma'), HEXTORAW('00CC'))");
      statement.execute("CREATE TABLE legacy_min_key ("
        + "id NUMBER(19) PRIMARY KEY, value VARCHAR2(20))");
      statement.execute("INSERT INTO legacy_min_key VALUES "
        + "(-9223372036854775808, 'min')");
      statement.execute("CREATE TABLE legacy_json ("
        + "id NUMBER(10) PRIMARY KEY, payload CLOB)");
      statement.execute("INSERT INTO legacy_json VALUES "
        + "(1, TO_CLOB('{\"b\": 2, \"a\": [1, true]}'))");
      statement.execute("CREATE TABLE legacy_generated ("
        + "id NUMBER(10) PRIMARY KEY, value VARCHAR2(20), doubled VARCHAR2(40))");
      statement.execute("INSERT INTO legacy_generated VALUES (1, 'abc', 'WRONG')");
      statement.execute("CREATE TABLE legacy_retry ("
        + "id NUMBER(10) PRIMARY KEY, value VARCHAR2(20))");
      statement.execute("INSERT INTO legacy_retry (id, value) "
        + "SELECT LEVEL, 'r' || LEVEL FROM dual CONNECT BY LEVEL <= 10");
      statement.execute("CREATE TABLE legacy_composite_retry ("
        + "a NUMBER(10), b NUMBER(10), value VARCHAR2(20), PRIMARY KEY (a, b))");
      statement.execute("INSERT INTO legacy_composite_retry (a, b, value) "
        + "SELECT LEVEL, 1, 'c' || LEVEL FROM dual CONNECT BY LEVEL <= 5");
    }

    try (
      Connection connection = DriverManager.getConnection(
        POSTGRES.getJdbcUrl(), POSTGRES.getUsername(), POSTGRES.getPassword());
      Statement statement = connection.createStatement()) {
      statement.execute("CREATE TABLE app_users ("
        + "id BIGINT GENERATED BY DEFAULT AS IDENTITY PRIMARY KEY, name VARCHAR(100))");
      statement.execute("CREATE TABLE app_bulk ("
        + "id BIGINT GENERATED BY DEFAULT AS IDENTITY PRIMARY KEY, value VARCHAR(50))");
      statement.execute("CREATE SCHEMA migration_target");
      statement.execute("CREATE TABLE migration_target.app_scoped ("
        + "id BIGINT GENERATED BY DEFAULT AS IDENTITY PRIMARY KEY, value VARCHAR(50))");
      statement.execute("CREATE TABLE app_parallel_lobs ("
        + "id BIGINT PRIMARY KEY, c TEXT, b BYTEA)");
      statement.execute("CREATE TABLE app_min_key (id BIGINT PRIMARY KEY, value TEXT)");
      statement.execute("CREATE TABLE app_json (id BIGINT PRIMARY KEY, payload JSONB)");
      statement.execute("CREATE TABLE app_generated (id BIGINT PRIMARY KEY, value TEXT,"
        + " doubled TEXT GENERATED ALWAYS AS (value || value) STORED)");
      statement.execute("CREATE TABLE app_retry (id BIGINT PRIMARY KEY, value TEXT)");
      statement.execute("CREATE TABLE app_composite_retry ("
        + "a BIGINT, b BIGINT, value TEXT, PRIMARY KEY (a, b))");
    }
  }

  @BeforeEach
  void cleanTarget() {
    DriverManagerDataSource target = target();
    org.springframework.jdbc.core.JdbcTemplate jdbc = new org.springframework.jdbc.core.JdbcTemplate(target);
    jdbc.execute("TRUNCATE TABLE app_users RESTART IDENTITY");
    jdbc.execute("TRUNCATE TABLE app_bulk RESTART IDENTITY");
    jdbc.execute("TRUNCATE TABLE migration_target.app_scoped RESTART IDENTITY");
    jdbc.execute("TRUNCATE TABLE app_parallel_lobs");
    jdbc.execute("TRUNCATE TABLE app_min_key");
    jdbc.execute("TRUNCATE TABLE app_json");
    jdbc.execute("TRUNCATE TABLE app_generated");
    jdbc.execute("TRUNCATE TABLE app_retry");
    jdbc.execute("TRUNCATE TABLE app_composite_retry");
    jdbc.execute("DROP TRIGGER IF EXISTS trg_fail_retry ON app_retry");
    jdbc.execute("DROP FUNCTION IF EXISTS fail_retry()");
    jdbc.execute("DROP INDEX IF EXISTS idx_app_users_name");
  }

  @Test
  void runsScriptsAppliesMappingValidatesSequencesAndVacuums() throws Exception {
    Map<String, String> options = new HashMap<>();
    options.put("barge.migration.include-tables[0]", "LEGACY_USERS");
    options.put("barge.migration.truncate-before-load", "true");
    options.put("barge.migration.table-mapping.LEGACY_USERS", "app_users");
    options.put("barge.migration.column-mapping.LEGACY_USERS.LEGACY_NAME", "name");
    options.put("barge.migration.pre-load-sql", "classpath:sql/pre-load.sql");
    options.put("barge.migration.post-load-sql", "classpath:sql/post-load.sql");
    options.put("barge.migration.vacuum-after-load", "true");

    MigrationReport report = run(options);

    assertThat(report.status()).isEqualTo("SUCCEEDED");
    assertThat(report.validated()).isTrue();
    assertThat(report.rowsLoaded()).isEqualTo(USER_ROWS);
    assertThat(count("app_users")).isEqualTo(USER_ROWS);
    assertThat(indexExists("idx_app_users_name")).isTrue();
    assertThat(sequenceLastValue("app_users_id_seq")).isGreaterThanOrEqualTo(USER_ROWS);
  }

  @Test
  void parallelRangesProduceTheSameRowsAndResumeIsIdempotent() throws Exception {
    Map<String, String> options = new HashMap<>();
    options.put("barge.migration.include-tables[0]", "LEGACY_BULK");
    options.put("barge.migration.truncate-before-load", "true");
    options.put("barge.migration.table-mapping.LEGACY_BULK", "app_bulk");
    options.put("barge.migration.range-parallelism", "4");
    options.put("barge.migration.chunk-size", "500");

    MigrationReport first = run(options);

    assertThat(first.status()).isEqualTo("SUCCEEDED");
    assertThat(first.validated()).isTrue();
    assertThat(count("app_bulk")).isEqualTo(BULK_ROWS);
    assertThat(sequenceLastValue("app_bulk_id_seq")).isGreaterThanOrEqualTo(BULK_ROWS);

    options.remove("barge.migration.truncate-before-load");
    options.put("barge.migration.resume-enabled", "true");

    MigrationReport second = run(options);

    assertThat(second.status()).isEqualTo("SUCCEEDED");
    assertThat(second.validated()).isTrue();
    assertThat(second.rowsLoaded()).isZero();
    assertThat(count("app_bulk")).isEqualTo(BULK_ROWS);
  }

  @Test
  void parallelRangesMaterializeLobsBeforeTheSourceConnectionIsReleased() throws Exception {
    Map<String, String> options = new HashMap<>();
    options.put("barge.migration.include-tables[0]", "LEGACY_LOBS");
    options.put("barge.migration.truncate-before-load", "true");
    options.put("barge.migration.table-mapping.LEGACY_LOBS", "app_parallel_lobs");
    options.put("barge.migration.range-parallelism", "2");
    options.put("barge.migration.chunk-size", "1");

    MigrationReport report = run(options);

    assertThat(report.status()).isEqualTo("SUCCEEDED");
    assertThat(report.validated()).isTrue();
    assertThat(report.rowsLoaded()).isEqualTo(3);
    assertThat(queryString("SELECT c FROM app_parallel_lobs WHERE id = 1")).isEqualTo("alpha");
    assertThat(queryBytes("SELECT b FROM app_parallel_lobs WHERE id = 2"))
      .containsExactly(0x00, (byte) 0xBB);
  }

  @Test
  void parallelRangesRejectAPageThatExceedsTheLobBudget() throws Exception {
    Map<String, String> options = new HashMap<>();
    options.put("barge.migration.include-tables[0]", "LEGACY_LOBS");
    options.put("barge.migration.truncate-before-load", "true");
    options.put("barge.migration.table-mapping.LEGACY_LOBS", "app_parallel_lobs");
    options.put("barge.migration.range-parallelism", "2");
    options.put("barge.migration.chunk-size", "2");
    options.put("barge.migration.max-lob-page-bytes", "1");

    assertThatThrownBy(() -> run(options))
      .isInstanceOf(MigrationConfigurationException.class)
      .hasMessageContaining("max-lob-page-bytes");
    assertThat(count("app_parallel_lobs")).isZero();
  }

  @Test
  void parallelRangesLoadTheMinimumLongKey() throws Exception {
    Map<String, String> options = new HashMap<>();
    options.put("barge.migration.include-tables[0]", "LEGACY_MIN_KEY");
    options.put("barge.migration.truncate-before-load", "true");
    options.put("barge.migration.table-mapping.LEGACY_MIN_KEY", "app_min_key");
    options.put("barge.migration.range-parallelism", "2");
    options.put("barge.migration.chunk-size", "1");

    MigrationReport report = run(options);

    assertThat(report.status()).isEqualTo("SUCCEEDED");
    assertThat(report.validated()).isTrue();
    assertThat(report.rowsLoaded()).isEqualTo(1);
    assertThat(count("app_min_key")).isEqualTo(1);
    assertThat(queryLong("SELECT id FROM app_min_key")).isEqualTo(Long.MIN_VALUE);
  }

  @Test
  void resolvesSequencesInASchemaOutsideTheSearchPath() throws Exception {
    Map<String, String> options = new HashMap<>();
    options.put("barge.migration.include-tables[0]", "LEGACY_SCOPED");
    options.put("barge.migration.truncate-before-load", "true");
    options.put("barge.migration.table-mapping.LEGACY_SCOPED", "app_scoped");
    options.put("barge.migration.target.schema", "migration_target");

    MigrationReport report = run(options);

    assertThat(report.status()).isEqualTo("SUCCEEDED");
    assertThat(report.validated()).isTrue();
    assertThat(report.rowsLoaded()).isEqualTo(SCOPED_ROWS);
    assertThat(count("migration_target.app_scoped")).isEqualTo(SCOPED_ROWS);
    assertThat(sequenceLastValue("migration_target.app_scoped_id_seq"))
      .isGreaterThanOrEqualTo(SCOPED_ROWS);
  }

  @Test
  void comparesJsonValuesCanonically() throws Exception {
    Map<String, String> options = new HashMap<>();
    options.put("barge.migration.include-tables[0]", "LEGACY_JSON");
    options.put("barge.migration.truncate-before-load", "true");
    options.put("barge.migration.table-mapping.LEGACY_JSON", "app_json");

    MigrationReport report = run(options);

    assertThat(report.status()).isEqualTo("SUCCEEDED");
    assertThat(report.validated()).isTrue();
    assertThat(queryString("SELECT payload->>'b' FROM app_json WHERE id = 1")).isEqualTo("2");
    assertThat(queryString("SELECT payload->'a'->>1 FROM app_json WHERE id = 1")).isEqualTo("true");
  }

  @Test
  void failsWhenAGeneratedTargetColumnDoesNotMatchTheSource() {
    Map<String, String> options = new HashMap<>();
    options.put("barge.migration.include-tables[0]", "LEGACY_GENERATED");
    options.put("barge.migration.truncate-before-load", "true");
    options.put("barge.migration.table-mapping.LEGACY_GENERATED", "app_generated");

    assertThatThrownBy(() -> run(options))
      .isInstanceOf(MigrationValidationException.class)
      .hasMessageContaining("doubled");
  }

  @Test
  void loadsIndependentTablesInParallel() throws Exception {
    Map<String, String> options = new HashMap<>();
    options.put("barge.migration.include-tables[0]", "LEGACY_USERS");
    options.put("barge.migration.include-tables[1]", "LEGACY_BULK");
    options.put("barge.migration.truncate-before-load", "true");
    options.put("barge.migration.table-parallelism", "2");
    options.put("barge.migration.table-mapping.LEGACY_USERS", "app_users");
    options.put("barge.migration.table-mapping.LEGACY_BULK", "app_bulk");
    options.put("barge.migration.column-mapping.LEGACY_USERS.LEGACY_NAME", "name");

    MigrationReport report = run(options);

    assertThat(report.status()).isEqualTo("SUCCEEDED");
    assertThat(report.validated()).isTrue();
    assertThat(report.rowsLoaded()).isEqualTo(USER_ROWS + BULK_ROWS);
    assertThat(count("app_users")).isEqualTo(USER_ROWS);
    assertThat(count("app_bulk")).isEqualTo(BULK_ROWS);
  }

  @Test
  void resumesARetryAfterTargetFailureMidTable() throws Exception {
    org.springframework.jdbc.core.JdbcTemplate jdbc =
      new org.springframework.jdbc.core.JdbcTemplate(target());
    jdbc.execute("CREATE OR REPLACE FUNCTION fail_retry() RETURNS trigger AS $$ "
      + "BEGIN IF NEW.id > 3 THEN RAISE EXCEPTION 'forced failure'; END IF; "
      + "RETURN NEW; END; $$ LANGUAGE plpgsql");
    jdbc.execute("CREATE TRIGGER trg_fail_retry BEFORE INSERT ON app_retry "
      + "FOR EACH ROW EXECUTE FUNCTION fail_retry()");
    Map<String, String> options = new HashMap<>();
    options.put("barge.migration.include-tables[0]", "LEGACY_RETRY");
    options.put("barge.migration.truncate-before-load", "true");
    options.put("barge.migration.table-mapping.LEGACY_RETRY", "app_retry");
    options.put("barge.migration.chunk-size", "3");

    try {
      assertThatThrownBy(() -> run(options)).isInstanceOf(RuntimeException.class);
    } finally {
      jdbc.execute("DROP TRIGGER IF EXISTS trg_fail_retry ON app_retry");
      jdbc.execute("DROP FUNCTION IF EXISTS fail_retry()");
    }

    assertThat(count("app_retry")).isEqualTo(3);

    options.remove("barge.migration.truncate-before-load");
    options.put("barge.migration.resume-enabled", "true");

    MigrationReport resumed = run(options);

    assertThat(resumed.status()).isEqualTo("SUCCEEDED");
    assertThat(resumed.validated()).isTrue();
    assertThat(resumed.rowsLoaded()).isEqualTo(7);
    assertThat(count("app_retry")).isEqualTo(10);
  }

  @Test
  void reloadsANonResumableCompositeKeyTableOnRetry() throws Exception {
    org.springframework.jdbc.core.JdbcTemplate jdbc =
      new org.springframework.jdbc.core.JdbcTemplate(target());
    jdbc.update("INSERT INTO app_composite_retry (a, b, value) VALUES (99, 1, 'stale')");
    Map<String, String> options = new HashMap<>();
    options.put("barge.migration.include-tables[0]", "LEGACY_COMPOSITE_RETRY");
    options.put("barge.migration.table-mapping.LEGACY_COMPOSITE_RETRY", "app_composite_retry");
    options.put("barge.migration.resume-enabled", "true");

    assertThatThrownBy(() -> run(options))
      .isInstanceOf(MigrationConflictException.class)
      .hasMessageContaining("reload-non-resumable-tables");

    options.put("barge.migration.reload-non-resumable-tables", "true");
    MigrationReport report = run(options);

    assertThat(report.status()).isEqualTo("SUCCEEDED");
    assertThat(report.validated()).isTrue();
    assertThat(count("app_composite_retry")).isEqualTo(5);
  }

  private MigrationReport run(Map<String, String> options) {
    DataSource target = target();

    try (AnnotationConfigApplicationContext context = new AnnotationConfigApplicationContext()) {
      context.registerBean("applicationDataSource", DataSource.class, () -> target);
      context.registerBean(BargeMigrationAutoConfiguration.class);

      Map<String, Object> properties = new HashMap<>();
      properties.put("barge.migration.source.url", ORACLE.getJdbcUrl());
      properties.put("barge.migration.source.username", ORACLE.getUsername());
      properties.put("barge.migration.source.password", ORACLE.getPassword());
      properties.put("barge.migration.target.datasource-bean-name", "applicationDataSource");
      properties.put("barge.migration.analyze-after-load", "false");
      properties.put("barge.migration.source-guard.enabled", "false");
      properties.putAll(options);

      context.getEnvironment().getPropertySources().addFirst(
        new MapPropertySource("test", properties));
      context.refresh();

      return context.getBean(MigrationRunner.class).runAll();
    }
  }

  private DriverManagerDataSource target() {
    return new DriverManagerDataSource(
      POSTGRES.getJdbcUrl(), POSTGRES.getUsername(), POSTGRES.getPassword());
  }

  private long count(String table) throws Exception {
    return queryLong("SELECT COUNT(*) FROM " + table);
  }

  private long sequenceLastValue(String sequence) throws Exception {
    return queryLong("SELECT last_value FROM " + sequence);
  }

  private boolean indexExists(String index) throws Exception {
    return queryLong("SELECT COUNT(*) FROM pg_indexes WHERE indexname = '" + index + "'") > 0;
  }

  private long queryLong(String sql) throws Exception {
    try (
      Connection connection = DriverManager.getConnection(
        POSTGRES.getJdbcUrl(), POSTGRES.getUsername(), POSTGRES.getPassword());
      Statement statement = connection.createStatement();
      ResultSet resultSet = statement.executeQuery(sql)) {
      resultSet.next();

      return resultSet.getLong(1);
    }
  }

  private String queryString(String sql) throws Exception {
    try (
      Connection connection = DriverManager.getConnection(
        POSTGRES.getJdbcUrl(), POSTGRES.getUsername(), POSTGRES.getPassword());
      Statement statement = connection.createStatement();
      ResultSet resultSet = statement.executeQuery(sql)) {
      resultSet.next();

      return resultSet.getString(1);
    }
  }

  private byte[] queryBytes(String sql) throws Exception {
    try (
      Connection connection = DriverManager.getConnection(
        POSTGRES.getJdbcUrl(), POSTGRES.getUsername(), POSTGRES.getPassword());
      Statement statement = connection.createStatement();
      ResultSet resultSet = statement.executeQuery(sql)) {
      resultSet.next();

      return resultSet.getBytes(1);
    }
  }
}
