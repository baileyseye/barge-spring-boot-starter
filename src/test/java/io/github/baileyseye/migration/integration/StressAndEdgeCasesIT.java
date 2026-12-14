package io.github.baileyseye.migration.integration;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.zaxxer.hikari.HikariDataSource;
import io.github.baileyseye.migration.config.BargeMigrationAutoConfiguration;
import io.github.baileyseye.migration.config.BargeMigrationProperties;
import io.github.baileyseye.migration.core.exception.MigrationConfigurationException;
import io.github.baileyseye.migration.core.exception.MigrationConflictException;
import io.github.baileyseye.migration.core.exception.MigrationException;
import io.github.baileyseye.migration.core.model.JobStatus;
import io.github.baileyseye.migration.core.model.MigrationReport;
import io.github.baileyseye.migration.job.JobSnapshot;
import io.github.baileyseye.migration.job.MigrationRunner;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.sql.Statement;
import java.sql.Timestamp;
import java.time.Duration;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.Map;
import javax.sql.DataSource;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.core.env.MapPropertySource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.oracle.OracleContainer;

/**
 * Bug and stress coverage for paths that are not exercised by the regular integration tests:
 * LIKE-pattern metadata collisions, partitioned targets, generated target columns, large gapped
 * key ranges with resume, oversized LOBs, many FK-linked tables and tables without a single
 * numeric primary key.
 */
@Tag("integration")
@Testcontainers(disabledWithoutDocker = true)
class StressAndEdgeCasesIT {

  private static final int STRESS_ROWS = 200_000;
  private static final int MANY_TABLES = 20;
  private static final int LOB_BYTES = 1_000_000;
  private static final int WIDE_COLUMNS = 200;
  private static final int CANCEL_ROWS = 100_000;

  @Container
  static final OracleContainer ORACLE = new OracleContainer("gvenzl/oracle-free:23-slim")
    .withStartupTimeout(Duration.ofMinutes(5));

  @Container
  static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("postgres:17-alpine");

  @BeforeAll
  static void prepareSchemas() throws Exception {
    try (Connection connection = oracleConnection();
         Statement statement = connection.createStatement()) {
      statement.execute("CREATE TABLE a_b (id NUMBER(10) PRIMARY KEY, only_ab VARCHAR2(20))");
      statement.execute("CREATE TABLE axb (id NUMBER(10) PRIMARY KEY, only_axb VARCHAR2(20))");
      statement.execute("INSERT INTO a_b VALUES (1, 'ab-1')");
      statement.execute("INSERT INTO a_b VALUES (2, 'ab-2')");
      statement.execute("INSERT INTO axb VALUES (1, 'axb-1')");

      statement.execute("CREATE TABLE pt_src (id NUMBER(10) PRIMARY KEY, d DATE, payload VARCHAR2(20))");
      statement.execute("INSERT INTO pt_src VALUES (1, DATE '2025-06-01', 'p1')");
      statement.execute("INSERT INTO pt_src VALUES (2, DATE '2026-03-02', 'p2')");

      statement.execute("CREATE TABLE bit_src (id NUMBER(10) PRIMARY KEY, flag NUMBER(1))");
      statement.execute("INSERT INTO bit_src VALUES (1, 1)");

      statement.execute("CREATE TABLE gen_src ("
        + "id NUMBER(10) PRIMARY KEY, value VARCHAR2(20), doubled VARCHAR2(40))");
      statement.execute("INSERT INTO gen_src VALUES (1, 'abc', 'abcabc')");

      statement.execute("CREATE TABLE stress_src ("
        + "id NUMBER(19) PRIMARY KEY, payload VARCHAR2(4000), ts TIMESTAMP(9), amount NUMBER(20,6))");
      statement.execute("INSERT INTO stress_src (id, payload, ts, amount) "
        + "SELECT LEVEL * 7 - 500000, "
        + "CASE WHEN MOD(LEVEL, 1000) = 0 "
        + "THEN 'q\" comma' || CHR(44) || ' line' || CHR(10) || 'юникод-' || LEVEL "
        + "ELSE 'row-' || LEVEL END, "
        + "TIMESTAMP '2026-01-01 00:00:00' + NUMTODSINTERVAL(LEVEL + 0.123456789, 'SECOND'), "
        + "LEVEL * 1.234567 FROM dual CONNECT BY LEVEL <= " + STRESS_ROWS);

      statement.execute("CREATE TABLE lob_src (id NUMBER(10) PRIMARY KEY, c CLOB, b BLOB)");
      insertLobRows();

      statement.execute("CREATE TABLE lock_src (id NUMBER(10) PRIMARY KEY, value VARCHAR2(20))");
      statement.execute("INSERT INTO lock_src VALUES (1, 'one')");

      statement.execute("CREATE TABLE composite_src ("
        + "a NUMBER(10), b NUMBER(10), val VARCHAR2(20), PRIMARY KEY (a, b))");
      statement.execute("INSERT INTO composite_src VALUES (1, 1, 'x')");
      statement.execute("INSERT INTO composite_src VALUES (1, 2, 'y')");
      statement.execute("INSERT INTO composite_src VALUES (2, 1, 'z')");
      statement.execute("CREATE TABLE nopk_src (a NUMBER(10), val VARCHAR2(20))");
      statement.execute("INSERT INTO nopk_src VALUES (1, 'n1')");
      statement.execute("INSERT INTO nopk_src VALUES (2, 'n2')");

      statement.execute("CREATE TABLE plain_number_src (id NUMBER PRIMARY KEY, val VARCHAR2(20))");
      statement.execute("INSERT INTO plain_number_src (id, val) "
        + "SELECT LEVEL, 'v' || LEVEL FROM dual CONNECT BY LEVEL <= 20");

      statement.execute("CREATE TABLE max_key_src (id NUMBER(19) PRIMARY KEY, val VARCHAR2(20))");
      statement.execute("INSERT INTO max_key_src VALUES (9223372036854775805, 'a')");
      statement.execute("INSERT INTO max_key_src VALUES (9223372036854775806, 'b')");
      statement.execute("INSERT INTO max_key_src VALUES (9223372036854775807, 'c')");

      statement.execute("CREATE TABLE overflow_src (id NUMBER(19) PRIMARY KEY, val VARCHAR2(20))");
      statement.execute("INSERT INTO overflow_src VALUES (9223372036854775808, 'too-big')");

      statement.execute("CREATE TABLE always_id_src (id NUMBER(10) PRIMARY KEY, val VARCHAR2(20))");
      statement.execute("INSERT INTO always_id_src VALUES (1, 'a')");
      statement.execute("INSERT INTO always_id_src VALUES (2, 'b')");
      statement.execute("INSERT INTO always_id_src VALUES (3, 'c')");

      statement.execute("CREATE TABLE cancel_src (id NUMBER(10) PRIMARY KEY, val VARCHAR2(50))");
      statement.execute("INSERT INTO cancel_src (id, val) "
        + "SELECT LEVEL, 'c' || LEVEL FROM dual CONNECT BY LEVEL <= 100000");

      statement.execute("CREATE TABLE tz_src ("
        + "id NUMBER(10) PRIMARY KEY, tstz TIMESTAMP(6) WITH TIME ZONE, ts TIMESTAMP(6))");
      statement.execute("INSERT INTO tz_src VALUES (1, "
        + "TIMESTAMP '2026-02-03 04:05:06.123456 +02:00', "
        + "TIMESTAMP '2026-02-03 04:05:06.123456')");

      statement.execute("CREATE TABLE empty_src (id NUMBER(10) PRIMARY KEY, val VARCHAR2(20))");
      prepareWideSource(statement);

      for (int index = 0; index < MANY_TABLES; index++) {
        statement.execute("CREATE TABLE many_" + two(index) + " ("
          + "id NUMBER(10) PRIMARY KEY, parent_id NUMBER(10))");
      }

      statement.execute("INSERT INTO many_00 (id, parent_id) "
        + "SELECT LEVEL, CAST(NULL AS NUMBER) FROM dual CONNECT BY LEVEL <= 5");

      for (int index = 1; index < MANY_TABLES; index++) {
        statement.execute("INSERT INTO many_" + two(index) + " (id, parent_id) "
          + "SELECT LEVEL, LEVEL FROM dual CONNECT BY LEVEL <= 5");
      }
    }

    try (Connection connection = postgresConnection();
         Statement statement = connection.createStatement()) {
      statement.execute("CREATE TABLE a_b (id bigint PRIMARY KEY, only_ab text, only_axb text)");
      statement.execute("CREATE TABLE pt_target (id bigint, d date, payload text) "
        + "PARTITION BY RANGE (d)");
      statement.execute("CREATE TABLE pt_target_2025 PARTITION OF pt_target "
        + "FOR VALUES FROM ('2025-01-01') TO ('2026-01-01')");
      statement.execute("CREATE TABLE pt_target_2026 PARTITION OF pt_target "
        + "FOR VALUES FROM ('2026-01-01') TO ('2027-01-01')");
      statement.execute("CREATE TABLE bit_target (id bigint PRIMARY KEY, flag bit(1))");
      statement.execute("CREATE TABLE gen_target (id bigint PRIMARY KEY, value text, "
        + "doubled text GENERATED ALWAYS AS (value || value) STORED)");
      statement.execute("CREATE TABLE stress_src (id bigint PRIMARY KEY, payload text, "
        + "ts timestamp, amount numeric(20,6))");
      statement.execute("CREATE TABLE lob_src (id bigint PRIMARY KEY, c text, b bytea)");
      statement.execute("CREATE TABLE lock_src (id bigint PRIMARY KEY, value text)");
      statement.execute("CREATE TABLE composite_src (a bigint, b bigint, val text, "
        + "PRIMARY KEY (a, b))");
      statement.execute("CREATE TABLE nopk_src (a bigint, val text)");
      statement.execute("CREATE TABLE plain_number_src (id bigint PRIMARY KEY, val text)");
      statement.execute("CREATE TABLE max_key_src (id bigint PRIMARY KEY, val text)");
      statement.execute("CREATE TABLE overflow_target (id numeric(19) PRIMARY KEY, val text)");
      statement.execute("CREATE TABLE always_id_src (id bigint GENERATED ALWAYS AS IDENTITY "
        + "PRIMARY KEY, val text)");
      statement.execute("CREATE TABLE cancel_src (id bigint PRIMARY KEY, val text)");
      statement.execute("CREATE TABLE tz_src (id bigint PRIMARY KEY, tstz timestamptz, ts timestamp)");
      statement.execute("CREATE TABLE empty_src (id bigint PRIMARY KEY, val text)");
      prepareWideTarget(statement);
      statement.execute("CREATE TABLE many_00 (id bigint PRIMARY KEY, parent_id bigint)");

      for (int index = 1; index < MANY_TABLES; index++) {
        statement.execute("CREATE TABLE many_" + two(index) + " (id bigint PRIMARY KEY, "
          + "parent_id bigint REFERENCES many_" + two(index - 1) + "(id))");
      }
    }
  }

  @Test
  void doesNotMergeColumnsFromTablesMatchingTheLikePattern() throws Exception {
    try (HikariDataSource target = targetDataSource();
         AnnotationConfigApplicationContext context = context(target,
           include("a_b"))) {
      MigrationReport report = context.getBean(MigrationRunner.class).runAll();

      assertThat(report.status()).isEqualTo("SUCCEEDED");
      assertThat(jdbc(target).queryForList("SELECT only_ab FROM a_b ORDER BY id", String.class))
        .containsExactly("ab-1", "ab-2");
    }
  }

  @Test
  void migratesIntoPartitionedParentThroughItsPartitions() throws Exception {
    try (HikariDataSource target = targetDataSource();
         AnnotationConfigApplicationContext context = context(target,
           Map.of("barge.migration.include-tables[0]", "pt_src",
             "barge.migration.table-mapping.PT_SRC", "pt_target"))) {
      MigrationReport report = context.getBean(MigrationRunner.class).runAll();

      assertThat(report.status()).isEqualTo("SUCCEEDED");
      assertThat(report.validated()).isTrue();
      JdbcTemplate jdbc = jdbc(target);
      assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM pt_target", Long.class)).isEqualTo(2L);
      assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM pt_target_2025", Long.class))
        .isEqualTo(1L);
      assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM pt_target_2026", Long.class))
        .isEqualTo(1L);
    }
  }

  @Test
  void rejectsBitTargetColumnDuringPlanning() throws Exception {
    try (HikariDataSource target = targetDataSource();
         AnnotationConfigApplicationContext context = context(target,
           Map.of("barge.migration.include-tables[0]", "bit_src",
             "barge.migration.table-mapping.BIT_SRC", "bit_target"))) {
      assertThatThrownBy(() -> context.getBean(MigrationRunner.class).runAll())
        .isInstanceOf(MigrationException.class)
        .hasMessageContaining("PostgreSQL bit");
    }
  }

  @Test
  void skipsAGeneratedTargetColumnThatAlsoExistsInTheSource() throws Exception {
    try (HikariDataSource target = targetDataSource();
         AnnotationConfigApplicationContext context = context(target,
           Map.of("barge.migration.include-tables[0]", "gen_src",
             "barge.migration.table-mapping.GEN_SRC", "gen_target"))) {
      MigrationReport report = context.getBean(MigrationRunner.class).runAll();

      assertThat(report.status()).isEqualTo("SUCCEEDED");
      assertThat(jdbc(target).queryForObject(
        "SELECT doubled FROM gen_target WHERE id = 1", String.class)).isEqualTo("abcabc");
    }
  }

  @Test
  void stressLoadsGappedNegativeKeysAndResumes() throws Exception {
    try (HikariDataSource target = targetDataSource();
         AnnotationConfigApplicationContext context = context(target,
           Map.of("barge.migration.include-tables[0]", "stress_src",
             "barge.migration.range-parallelism", "4",
             "barge.migration.chunk-size", "2000",
             "barge.migration.allow-timestamp-precision-loss", "true"))) {
      MigrationRunner runner = context.getBean(MigrationRunner.class);
      MigrationReport report = runner.runAll();

      assertThat(report.status()).isEqualTo("SUCCEEDED");
      assertThat(report.validated()).isTrue();
      assertThat(report.rowsLoaded()).isEqualTo(STRESS_ROWS);

      JdbcTemplate jdbc = jdbc(target);
      assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM stress_src", Long.class))
        .isEqualTo((long) STRESS_ROWS);
      assertThat(jdbc.queryForObject("SELECT MIN(id) FROM stress_src", Long.class))
        .isEqualTo(7L - 500_000L);
      assertThat(jdbc.queryForObject("SELECT MAX(id) FROM stress_src", Long.class))
        .isEqualTo(STRESS_ROWS * 7L - 500_000L);
      assertThat(jdbc.queryForObject("SELECT payload FROM stress_src WHERE id = ?", String.class,
        7_000L - 500_000L)).isEqualTo("q\" comma, line\nюникод-1000");

      try (Connection connection = oracleConnection();
           Statement statement = connection.createStatement()) {
        statement.execute("INSERT INTO stress_src (id, payload, ts, amount) "
          + "SELECT 900000 + LEVEL * 7, 'more-' || LEVEL, "
          + "TIMESTAMP '2026-02-01 00:00:00' + NUMTODSINTERVAL(LEVEL, 'SECOND'), LEVEL "
          + "FROM dual CONNECT BY LEVEL <= 1000");
      }

      BargeMigrationProperties properties = context.getBean(BargeMigrationProperties.class);
      properties.setResumeEnabled(true);
      MigrationReport resumed = runner.run("stress_src");

      assertThat(resumed.status()).isEqualTo("SUCCEEDED");
      assertThat(resumed.rowsLoaded()).isEqualTo(1000);
      assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM stress_src", Long.class))
        .isEqualTo((long) STRESS_ROWS + 1000);
    }
  }

  @Test
  void streamsLargeLobsAndEnforcesThePageBudget() throws Exception {
    try (HikariDataSource target = targetDataSource();
         AnnotationConfigApplicationContext context = context(target,
           include("lob_src"))) {
      MigrationReport report = context.getBean(MigrationRunner.class).runAll();

      assertThat(report.status()).isEqualTo("SUCCEEDED");
      JdbcTemplate jdbc = jdbc(target);
      assertThat(jdbc.queryForObject("SELECT LENGTH(c) FROM lob_src WHERE id = 3", Integer.class))
        .isEqualTo(LOB_BYTES);
      assertThat(jdbc.queryForObject("SELECT OCTET_LENGTH(b) FROM lob_src WHERE id = 3", Integer.class))
        .isEqualTo(LOB_BYTES);
    }

    try (HikariDataSource target = targetDataSource();
         AnnotationConfigApplicationContext context = context(target,
           Map.of("barge.migration.include-tables[0]", "lob_src",
             "barge.migration.range-parallelism", "2",
             "barge.migration.chunk-size", "10",
             "barge.migration.max-lob-page-bytes", "65536"))) {
      jdbc(target).execute("TRUNCATE TABLE lob_src");

      assertThatThrownBy(() -> context.getBean(MigrationRunner.class).runAll())
        .isInstanceOf(MigrationConfigurationException.class)
        .hasMessageContaining("max-lob-page-bytes");
    }
  }

  @Test
  void loadsManyTablesInForeignKeyOrder() throws Exception {
    Map<String, String> options = new HashMap<>();

    for (int index = 0; index < MANY_TABLES; index++) {
      options.put("barge.migration.include-tables[" + index + "]", "many_" + two(index));
    }

    try (HikariDataSource target = targetDataSource();
         AnnotationConfigApplicationContext context = context(target, options)) {
      MigrationReport report = context.getBean(MigrationRunner.class).runAll();

      assertThat(report.status()).isEqualTo("SUCCEEDED");
      assertThat(report.tables()).hasSize(MANY_TABLES);
      JdbcTemplate jdbc = jdbc(target);

      for (int index = 0; index < MANY_TABLES; index++) {
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM many_" + two(index), Long.class))
          .isEqualTo(5L);
      }
    }
  }

  @Test
  void loadsTablesWithoutASingleNumericPrimaryKey() throws Exception {
    Map<String, String> options = new LinkedHashMap<>();
    options.put("barge.migration.include-tables[0]", "composite_src");
    options.put("barge.migration.include-tables[1]", "nopk_src");

    try (HikariDataSource target = targetDataSource();
         AnnotationConfigApplicationContext context = context(target, options)) {
      MigrationReport report = context.getBean(MigrationRunner.class).runAll();

      assertThat(report.status()).isEqualTo("SUCCEEDED");
      assertThat(jdbc(target).queryForObject("SELECT COUNT(*) FROM composite_src", Long.class))
        .isEqualTo(3L);
      assertThat(jdbc(target).queryForObject("SELECT COUNT(*) FROM nopk_src", Long.class))
        .isEqualTo(2L);
    }
  }

  @Test
  void rejectsASecondMigrationWhileTheAdvisoryLockIsHeld() throws Exception {
    try (Connection lock = postgresConnection();
         Statement statement = lock.createStatement()) {
      statement.executeQuery("SELECT pg_try_advisory_lock(7346287123456789)").next();

      try (HikariDataSource target = targetDataSource();
           AnnotationConfigApplicationContext context = context(target, include("lock_src"))) {
        assertThatThrownBy(() -> context.getBean(MigrationRunner.class).runAll())
          .isInstanceOf(MigrationConflictException.class)
          .hasMessageContaining("advisory lock");
      } finally {
        statement.execute("SELECT pg_advisory_unlock(7346287123456789)");
      }
    }
  }

  @Test
  void resumesAPlainNumberPrimaryKey() throws Exception {
    try (HikariDataSource target = targetDataSource();
         AnnotationConfigApplicationContext context = context(target, include("plain_number_src"))) {
      MigrationRunner runner = context.getBean(MigrationRunner.class);

      assertThat(runner.runAll().status()).isEqualTo("SUCCEEDED");
      context.getBean(BargeMigrationProperties.class).setResumeEnabled(true);
      MigrationReport resumed = runner.run("plain_number_src");

      assertThat(resumed.status()).isEqualTo("SUCCEEDED");
      assertThat(resumed.rowsLoaded()).isZero();
      assertThat(jdbc(target).queryForObject("SELECT COUNT(*) FROM plain_number_src", Long.class))
        .isEqualTo(20L);
    }
  }

  @Test
  void migratesTheLongMaxKeyWithParallelRanges() throws Exception {
    try (HikariDataSource target = targetDataSource();
         AnnotationConfigApplicationContext context = context(target,
           Map.of("barge.migration.include-tables[0]", "max_key_src",
             "barge.migration.range-parallelism", "4"))) {
      MigrationReport report = context.getBean(MigrationRunner.class).runAll();

      assertThat(report.status()).isEqualTo("SUCCEEDED");
      assertThat(report.validated()).isTrue();
      JdbcTemplate jdbc = jdbc(target);
      assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM max_key_src", Long.class)).isEqualTo(3L);
      assertThat(jdbc.queryForObject("SELECT MAX(id) FROM max_key_src", Long.class))
        .isEqualTo(Long.MAX_VALUE);
    }
  }

  @Test
  void rejectsANumber19KeyAboveTheLongRange() throws Exception {
    try (HikariDataSource target = targetDataSource();
         AnnotationConfigApplicationContext context = context(target,
           Map.of("barge.migration.include-tables[0]", "overflow_src",
             "barge.migration.table-mapping.OVERFLOW_SRC", "overflow_target"))) {
      assertThatThrownBy(() -> context.getBean(MigrationRunner.class).runAll())
        .isInstanceOf(MigrationException.class)
        .hasMessageContaining("64-bit range");
    }
  }

  @Test
  void copiesIntoAGeneratedAlwaysIdentityTarget() throws Exception {
    try (HikariDataSource target = targetDataSource();
         AnnotationConfigApplicationContext context = context(target, include("always_id_src"))) {
      MigrationReport report = context.getBean(MigrationRunner.class).runAll();

      assertThat(report.status()).isEqualTo("SUCCEEDED");
      JdbcTemplate jdbc = jdbc(target);
      assertThat(jdbc.queryForList("SELECT id FROM always_id_src ORDER BY id", Long.class))
        .containsExactly(1L, 2L, 3L);
      assertThat(jdbc.queryForObject("SELECT last_value FROM always_id_src_id_seq", Long.class))
        .isGreaterThanOrEqualTo(3L);
    }
  }

  @Test
  void cancelsMidLoadAndResumesWithoutLosingRows() throws Exception {
    try (HikariDataSource target = targetDataSource();
         AnnotationConfigApplicationContext context = context(target,
           Map.of("barge.migration.include-tables[0]", "cancel_src",
             "barge.migration.chunk-size", "100"))) {
      MigrationRunner runner = context.getBean(MigrationRunner.class);
      String jobId = runner.runAsync("cancel_src");
      long deadline = System.nanoTime() + Duration.ofSeconds(60).toNanos();
      JobSnapshot snapshot = runner.getJob(jobId);

      while (snapshot.status() == JobStatus.RUNNING && snapshot.rowsLoaded() == 0
        && System.nanoTime() < deadline) {
        Thread.sleep(5);
        snapshot = runner.getJob(jobId);
      }

      assertThat(snapshot.status()).isEqualTo(JobStatus.RUNNING);
      runner.cancel(jobId);
      assertThat(runner.awaitActiveJobs(Duration.ofSeconds(120))).isTrue();
      assertThat(runner.getStatus(jobId)).isEqualTo(JobStatus.CANCELLED);

      context.getBean(BargeMigrationProperties.class).setResumeEnabled(true);
      MigrationReport resumed = runner.run("cancel_src");

      assertThat(resumed.status()).isEqualTo("SUCCEEDED");
      assertThat(resumed.validated()).isTrue();
      assertThat(jdbc(target).queryForObject("SELECT COUNT(*) FROM cancel_src", Long.class))
        .isEqualTo((long) CANCEL_ROWS);
    }
  }

  @Test
  void migratesTimestampWithTimeZoneRegardlessOfTargetSessionZone() throws Exception {
    try (HikariDataSource target = targetDataSource("SET TIME ZONE 'America/New_York'");
         AnnotationConfigApplicationContext context = context(target, include("tz_src"))) {
      MigrationReport report = context.getBean(MigrationRunner.class).runAll();

      assertThat(report.status()).isEqualTo("SUCCEEDED");
      assertThat(report.validated()).isTrue();
      JdbcTemplate jdbc = jdbc(target);
      assertThat(jdbc.queryForObject("SELECT tstz AT TIME ZONE 'UTC' FROM tz_src", Timestamp.class))
        .isEqualTo(Timestamp.valueOf("2026-02-03 02:05:06.123456"));
      assertThat(jdbc.queryForObject("SELECT ts FROM tz_src", Timestamp.class))
        .isEqualTo(Timestamp.valueOf("2026-02-03 04:05:06.123456"));
    }
  }

  @Test
  void migratesAnEmptyTable() throws Exception {
    try (HikariDataSource target = targetDataSource();
         AnnotationConfigApplicationContext context = context(target,
           Map.of("barge.migration.include-tables[0]", "empty_src",
             "barge.migration.range-parallelism", "4"))) {
      MigrationReport report = context.getBean(MigrationRunner.class).runAll();

      assertThat(report.status()).isEqualTo("SUCCEEDED");
      assertThat(report.rowsLoaded()).isZero();
      assertThat(jdbc(target).queryForObject("SELECT COUNT(*) FROM empty_src", Long.class))
        .isZero();
    }
  }

  @Test
  void migratesAWideTable() throws Exception {
    try (HikariDataSource target = targetDataSource();
         AnnotationConfigApplicationContext context = context(target, include("wide_src"))) {
      MigrationReport report = context.getBean(MigrationRunner.class).runAll();

      assertThat(report.status()).isEqualTo("SUCCEEDED");
      assertThat(report.validated()).isTrue();
      JdbcTemplate jdbc = jdbc(target);
      assertThat(jdbc.queryForObject("SELECT c001 FROM wide_src", Integer.class)).isEqualTo(1);
      assertThat(jdbc.queryForObject("SELECT c200 FROM wide_src", Integer.class)).isEqualTo(200);
    }
  }

  private static void prepareWideSource(Statement statement) throws SQLException {
    StringBuilder ddl = new StringBuilder("CREATE TABLE wide_src (id NUMBER(10) PRIMARY KEY");
    StringBuilder insert = new StringBuilder("INSERT INTO wide_src (id");
    StringBuilder values = new StringBuilder(") VALUES (1");

    for (int index = 1; index <= WIDE_COLUMNS; index++) {
      String column = three(index);
      ddl.append(", c").append(column).append(" NUMBER(10)");
      insert.append(", c").append(column);
      values.append(", ").append(index);
    }

    statement.execute(ddl.append(")").toString());
    statement.execute(insert.append(values).append(")").toString());
  }

  private static void prepareWideTarget(Statement statement) throws SQLException {
    StringBuilder ddl = new StringBuilder("CREATE TABLE wide_src (id bigint PRIMARY KEY");

    for (int index = 1; index <= WIDE_COLUMNS; index++) {
      ddl.append(", c").append(three(index)).append(" numeric(10)");
    }

    statement.execute(ddl.append(")").toString());
  }

  private static void insertLobRows() throws Exception {
    byte[] bigBlob = new byte[LOB_BYTES];

    for (int index = 0; index < bigBlob.length; index++) {
      bigBlob[index] = (byte) (index % 251);
    }

    try (Connection connection = oracleConnection();
         PreparedStatement statement = connection.prepareStatement(
           "INSERT INTO lob_src (id, c, b) VALUES (?, ?, ?)")) {
      for (int id = 1; id <= 5; id++) {
        statement.setInt(1, id);

        if (id == 3) {
          statement.setString(2, "x".repeat(LOB_BYTES));
          statement.setBytes(3, bigBlob);
        } else {
          statement.setString(2, "small-" + id);
          statement.setBytes(3, new byte[]{1, 2, 3});
        }

        statement.executeUpdate();
      }
    }
  }

  private static AnnotationConfigApplicationContext context(
    DataSource target,
    Map<String, String> options) {
    AnnotationConfigApplicationContext context = new AnnotationConfigApplicationContext();
    context.registerBean("applicationDataSource", DataSource.class, () -> target);
    context.registerBean(BargeMigrationAutoConfiguration.class);
    Map<String, Object> properties = new HashMap<>();
    properties.put("barge.migration.source.url", ORACLE.getJdbcUrl());
    properties.put("barge.migration.source.username", ORACLE.getUsername());
    properties.put("barge.migration.source.password", ORACLE.getPassword());
    properties.put("barge.migration.target.datasource-bean-name", "applicationDataSource");
    properties.put("barge.migration.source-guard.enabled", "false");
    properties.put("barge.migration.analyze-after-load", "false");
    properties.putAll(options);
    context.getEnvironment().getPropertySources()
      .addFirst(new MapPropertySource("stress-test", properties));
    context.refresh();

    return context;
  }

  private static Map<String, String> include(String table) {
    return Map.of("barge.migration.include-tables[0]", table);
  }

  private static HikariDataSource targetDataSource() {
    return targetDataSource(null);
  }

  private static HikariDataSource targetDataSource(String connectionInitSql) {
    HikariDataSource dataSource = new HikariDataSource();
    dataSource.setJdbcUrl(POSTGRES.getJdbcUrl());
    dataSource.setUsername(POSTGRES.getUsername());
    dataSource.setPassword(POSTGRES.getPassword());
    dataSource.setMaximumPoolSize(10);

    if (connectionInitSql != null) {
      dataSource.setConnectionInitSql(connectionInitSql);
    }

    return dataSource;
  }

  private static JdbcTemplate jdbc(DataSource dataSource) {
    return new JdbcTemplate(dataSource);
  }

  private static Connection oracleConnection() throws SQLException {
    return DriverManager.getConnection(
      ORACLE.getJdbcUrl(), ORACLE.getUsername(), ORACLE.getPassword());
  }

  private static Connection postgresConnection() throws SQLException {
    return DriverManager.getConnection(
      POSTGRES.getJdbcUrl(), POSTGRES.getUsername(), POSTGRES.getPassword());
  }

  private static String two(int value) {
    return String.format("%02d", value);
  }

  private static String three(int value) {
    return String.format("%03d", value);
  }
}
