package io.github.baileyseye.migration.integration;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.baileyseye.migration.config.BargeMigrationAutoConfiguration;
import io.github.baileyseye.migration.core.model.MigrationReport;
import io.github.baileyseye.migration.job.MigrationRunner;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.Statement;
import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import javax.sql.DataSource;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.core.env.MapPropertySource;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.oracle.OracleContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

/** Exercises the Oracle/PostgreSQL type matrix through a real Oracle instance. */
@Tag("integration")
@Testcontainers(disabledWithoutDocker = true)
class TypeMatrixIT {

  @Container
  static final OracleContainer ORACLE = new OracleContainer("gvenzl/oracle-free:23-slim")
    .withStartupTimeout(Duration.ofMinutes(5));

  @Container
  static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("postgres:17-alpine");

  @BeforeAll
  static void prepareSchemas() throws Exception {
    try (
      Connection connection = DriverManager.getConnection(
        ORACLE.getJdbcUrl(), ORACLE.getUsername(), ORACLE.getPassword());
      Statement statement = connection.createStatement()) {
      statement.execute("CREATE TABLE app_types ("
        + "id NUMBER(10) PRIMARY KEY,"
        + "n38 NUMBER(38,0),"
        + "n12_4 NUMBER(12,4),"
        + "v_unicode VARCHAR2(200),"
        + "v_char CHAR(5),"
        + "c CLOB,"
        + "b BLOB,"
        + "d DATE,"
        + "ts TIMESTAMP(6),"
        + "tstz TIMESTAMP(6) WITH TIME ZONE,"
        + "raw_col RAW(16),"
        + "bf BINARY_FLOAT,"
        + "bd BINARY_DOUBLE,"
        + "i_ds INTERVAL DAY(2) TO SECOND(6),"
        + "i_ym INTERVAL YEAR(2) TO MONTH)");
      statement.execute("INSERT INTO app_types (id, n38, n12_4, v_unicode, v_char, c, b, d, ts,"
        + " tstz, raw_col, bf, bd, i_ds, i_ym) VALUES ("
        + "1,"
        + "12345678901234567890123456789012345678,"
        + "-12345678.9012,"
        + "'Privet, mir',"
        + "'ab',"
        + "TO_CLOB('line1' || CHR(10) || 'line2 \"quote\"'),"
        + "HEXTORAW('00DEADBEEF00'),"
        + "DATE '2026-02-03',"
        + "TIMESTAMP '2026-02-03 04:05:06.123456',"
        + "TIMESTAMP '2026-02-03 04:05:06.123456 +02:00',"
        + "HEXTORAW('00FF10'),"
        + "1.5f,"
        + "2.25d,"
        + "INTERVAL '1 02:03:04.123456' DAY TO SECOND,"
        + "INTERVAL '1-2' YEAR TO MONTH)");
      statement.execute("CREATE TABLE app_precision ("
        + "id NUMBER(10) PRIMARY KEY,"
        + "v_char CHAR(5),"
        + "ts TIMESTAMP(9),"
        + "tstz TIMESTAMP(9) WITH TIME ZONE)");
      statement.execute("INSERT INTO app_precision VALUES ("
        + "1, 'ab', TIMESTAMP '2026-02-03 04:05:06.123456789',"
        + "TIMESTAMP '2026-02-03 04:05:06.123456789 +02:00')");

      try (PreparedStatement update = connection.prepareStatement(
        "UPDATE app_types SET v_unicode = ? WHERE id = 1")) {
        update.setString(1, "Привет, 世界");
        update.executeUpdate();
      }
    }

    try (
      Connection connection = DriverManager.getConnection(
        POSTGRES.getJdbcUrl(), POSTGRES.getUsername(), POSTGRES.getPassword());
      Statement statement = connection.createStatement()) {
      statement.execute("CREATE TABLE app_types ("
        + "id BIGINT PRIMARY KEY,"
        + "n38 NUMERIC(38),"
        + "n12_4 NUMERIC(12,4),"
        + "v_unicode TEXT,"
        + "v_char CHAR(5),"
        + "c TEXT,"
        + "b BYTEA,"
        + "d TIMESTAMP,"
        + "ts TIMESTAMP,"
        + "tstz TIMESTAMPTZ,"
        + "raw_col BYTEA,"
        + "bf REAL,"
        + "bd DOUBLE PRECISION,"
        + "i_ds INTERVAL,"
        + "i_ym INTERVAL)");
      statement.execute("CREATE TABLE app_precision ("
        + "id BIGINT PRIMARY KEY,"
        + "v_char TEXT,"
        + "ts TIMESTAMP,"
        + "tstz TIMESTAMPTZ)");
    }
  }

  @Test
  void migratesTheSupportedTypeMatrixWithFullValidation() throws Exception {
    DataSource target = new DriverManagerDataSource(
      POSTGRES.getJdbcUrl(), POSTGRES.getUsername(), POSTGRES.getPassword());

    try (AnnotationConfigApplicationContext context = new AnnotationConfigApplicationContext()) {
      context.registerBean("applicationDataSource", DataSource.class, () -> target);
      context.registerBean(BargeMigrationAutoConfiguration.class);
      context.getEnvironment().getPropertySources().addFirst(new MapPropertySource("test", Map.of(
        "barge.migration.source.url", ORACLE.getJdbcUrl(),
        "barge.migration.source.username", ORACLE.getUsername(),
        "barge.migration.source.password", ORACLE.getPassword(),
        "barge.migration.target.datasource-bean-name", "applicationDataSource",
        "barge.migration.include-tables[0]", "app_types",
        "barge.migration.analyze-after-load", "false",
        "barge.migration.source-guard.enabled", "false"
      )));
      context.refresh();

      MigrationReport report = context.getBean(MigrationRunner.class).runAll();

      assertThat(report.status()).isEqualTo("SUCCEEDED");
      assertThat(report.validated()).isTrue();
      assertThat(report.rowsLoaded()).isEqualTo(1);
    }

    try (
      Connection connection = DriverManager.getConnection(
        POSTGRES.getJdbcUrl(), POSTGRES.getUsername(), POSTGRES.getPassword());
      Statement statement = connection.createStatement();
      ResultSet resultSet = statement.executeQuery("SELECT * FROM app_types")) {
      assertThat(resultSet.next()).isTrue();
      assertThat(resultSet.getBigDecimal("n38").toPlainString())
        .isEqualTo("12345678901234567890123456789012345678");
      assertThat(resultSet.getBigDecimal("n12_4").toPlainString()).isEqualTo("-12345678.9012");
      assertThat(resultSet.getString("v_unicode")).isEqualTo("Привет, 世界");
      assertThat(resultSet.getString("v_char")).isEqualTo("ab   ");
      assertThat(resultSet.getString("c")).contains("line2 \"quote\"");
      assertThat(resultSet.getBytes("b")).containsExactly(0x00, (byte) 0xDE, (byte) 0xAD,
        (byte) 0xBE, (byte) 0xEF, 0x00);
      assertThat(resultSet.getTimestamp("d").toLocalDateTime().toLocalDate().toString())
        .isEqualTo("2026-02-03");
      assertThat(resultSet.getTimestamp("ts").toLocalDateTime().toString())
        .isEqualTo("2026-02-03T04:05:06.123456");
      assertThat(resultSet.getTimestamp("tstz").toInstant())
        .isEqualTo(Instant.parse("2026-02-03T02:05:06.123456Z"));
      assertThat(resultSet.getString("raw_col")).isEqualTo("\\x00ff10");
      assertThat(resultSet.getFloat("bf")).isEqualTo(1.5f);
      assertThat(resultSet.getDouble("bd")).isEqualTo(2.25d);
      assertThat(resultSet.getString("i_ds")).contains("02:03:04.123456");
      assertThat(resultSet.getString("i_ym")).contains("1 year 2 mons");
    }
  }

  @Test
  void validatesNanosecondTimestampsAndCharPaddingAgainstTextTargets() throws Exception {
    MigrationReport aggregate = run(Map.of(
      "barge.migration.include-tables[0]", "app_precision",
      "barge.migration.truncate-before-load", "true",
      "barge.migration.allow-timestamp-precision-loss", "true",
      "barge.migration.validate-checksums", "false"));
    MigrationReport checksum = run(Map.of(
      "barge.migration.include-tables[0]", "app_precision",
      "barge.migration.truncate-before-load", "true",
      "barge.migration.allow-timestamp-precision-loss", "true",
      "barge.migration.validate-checksums", "true"));

    assertThat(aggregate.status()).isEqualTo("SUCCEEDED");
    assertThat(aggregate.validated()).isTrue();
    assertThat(checksum.status()).isEqualTo("SUCCEEDED");
    assertThat(checksum.validated()).isTrue();

    try (
      Connection connection = DriverManager.getConnection(
        POSTGRES.getJdbcUrl(), POSTGRES.getUsername(), POSTGRES.getPassword());
      Statement statement = connection.createStatement();
      ResultSet resultSet = statement.executeQuery("SELECT * FROM app_precision")) {
      assertThat(resultSet.next()).isTrue();
      assertThat(resultSet.getString("v_char")).isEqualTo("ab   ");
      assertThat(resultSet.getTimestamp("ts").toLocalDateTime().toString())
        .isEqualTo("2026-02-03T04:05:06.123457");
      assertThat(resultSet.getObject("tstz", java.time.OffsetDateTime.class).toInstant())
        .isEqualTo(Instant.parse("2026-02-03T02:05:06.123457Z"));
    }
  }

  private MigrationReport run(Map<String, Object> options) {
    DataSource target = new DriverManagerDataSource(
      POSTGRES.getJdbcUrl(), POSTGRES.getUsername(), POSTGRES.getPassword());
    java.util.Map<String, Object> properties = new java.util.HashMap<>();
    properties.put("barge.migration.source.url", ORACLE.getJdbcUrl());
    properties.put("barge.migration.source.username", ORACLE.getUsername());
    properties.put("barge.migration.source.password", ORACLE.getPassword());
    properties.put("barge.migration.target.datasource-bean-name", "applicationDataSource");
    properties.put("barge.migration.analyze-after-load", "false");
    properties.put("barge.migration.source-guard.enabled", "false");
    properties.putAll(options);

    try (AnnotationConfigApplicationContext context = new AnnotationConfigApplicationContext()) {
      context.registerBean("applicationDataSource", DataSource.class, () -> target);
      context.registerBean(BargeMigrationAutoConfiguration.class);
      context.getEnvironment().getPropertySources().addFirst(
        new MapPropertySource("test", properties));
      context.refresh();

      return context.getBean(MigrationRunner.class).runAll();
    }
  }
}

