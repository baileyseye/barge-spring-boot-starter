package io.github.baileyseye.migration.integration;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.baileyseye.migration.config.BargeMigrationAutoConfiguration;
import io.github.baileyseye.migration.config.BargeMigrationProperties;
import io.github.baileyseye.migration.core.model.MigrationReport;
import io.github.baileyseye.migration.job.MigrationRunner;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.Statement;
import java.time.Duration;
import javax.sql.DataSource;
import org.junit.jupiter.api.AfterAll;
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

/** End-to-end Oracle Database Free to PostgreSQL migration, including resume. */
@Tag("integration")
@Testcontainers(disabledWithoutDocker = true)
class OracleToPostgresMigrationIT {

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
      statement.execute("CREATE TABLE app_users ("
        + "id NUMBER(10) PRIMARY KEY, name VARCHAR2(100), created_at DATE)");
      statement.execute("INSERT INTO app_users (id, name, created_at) VALUES (1, 'Alice', DATE '2026-01-01')");
      statement.execute("INSERT INTO app_users (id, name, created_at) VALUES (2, 'Bob', DATE '2026-01-02')");
      statement.execute("INSERT INTO app_users (id, name, created_at) VALUES (3, 'Carol', DATE '2026-01-03')");
      statement.execute("CREATE TABLE app_orders ("
        + "id NUMBER(10) PRIMARY KEY, user_id NUMBER(10), amount NUMBER(12,2))");
      statement.execute("INSERT INTO app_orders (id, user_id, amount) VALUES (10, 1, 99.50)");
      statement.execute("INSERT INTO app_orders (id, user_id, amount) VALUES (11, 2, 10.00)");
      statement.execute("CREATE TABLE app_lobs ("
        + "id NUMBER(10) PRIMARY KEY, txt CLOB, bin BLOB, flag NUMBER(1,0))");
      statement.execute("INSERT INTO app_lobs (id, txt, bin, flag) VALUES "
        + "(1, TO_CLOB('hello, \"world\"'), HEXTORAW('DEADBEEF'), 1)");
      statement.execute("INSERT INTO app_lobs (id, txt, bin, flag) VALUES (2, NULL, NULL, 0)");
    }

    try (
      Connection connection = DriverManager.getConnection(
        POSTGRES.getJdbcUrl(), POSTGRES.getUsername(), POSTGRES.getPassword());
      Statement statement = connection.createStatement()) {
      statement.execute("CREATE TABLE app_users ("
        + "id BIGINT PRIMARY KEY, name VARCHAR(100), created_at TIMESTAMP)");
      statement.execute("CREATE TABLE app_orders ("
        + "id BIGINT PRIMARY KEY, user_id BIGINT, amount NUMERIC(12,2))");
      statement.execute("CREATE TABLE app_lobs ("
        + "id BIGINT PRIMARY KEY, txt TEXT, bin BYTEA, flag BOOLEAN)");
    }
  }

  @AfterAll
  static void stop() {
    // Testcontainers stops the containers.
  }

  @Test
  void migratesTwoTablesAndResumesAnInterruptedLoad() throws Exception {
    DataSource target = new DriverManagerDataSource(
      POSTGRES.getJdbcUrl(), POSTGRES.getUsername(), POSTGRES.getPassword());

    try (AnnotationConfigApplicationContext context = new AnnotationConfigApplicationContext()) {
      context.registerBean("applicationDataSource", DataSource.class, () -> target);
      context.registerBean(BargeMigrationAutoConfiguration.class);
      context.getEnvironment().getPropertySources().addFirst(new MapPropertySource("test", java.util.Map.of(
        "barge.migration.source.url", ORACLE.getJdbcUrl(),
        "barge.migration.source.username", ORACLE.getUsername(),
        "barge.migration.source.password", ORACLE.getPassword(),
        "barge.migration.target.datasource-bean-name", "applicationDataSource",
        "barge.migration.include-tables[0]", "app_users",
        "barge.migration.include-tables[1]", "app_orders",
        "barge.migration.include-tables[2]", "app_lobs",
        "barge.migration.chunk-size", "2",
        "barge.migration.analyze-after-load", "false",
        "barge.migration.source-guard.enabled", "false"
      )));
      context.refresh();

      MigrationRunner runner = context.getBean(MigrationRunner.class);
      MigrationReport report = runner.runAll();

      assertThat(report.status()).isEqualTo("SUCCEEDED");
      assertThat(report.validated()).isTrue();
      assertThat(report.rowsLoaded()).isEqualTo(7);
      assertThat(count(target, "app_users")).isEqualTo(3);
      assertThat(count(target, "app_orders")).isEqualTo(2);
      assertThat(count(target, "app_lobs")).isEqualTo(2);

      try (
        Connection connection = DriverManager.getConnection(
          ORACLE.getJdbcUrl(), ORACLE.getUsername(), ORACLE.getPassword());
        Statement statement = connection.createStatement()) {
        statement.execute("INSERT INTO app_users (id, name, created_at) VALUES (4, 'Dave', DATE '2026-01-04')");
      }

      try (
        Connection connection = DriverManager.getConnection(
          POSTGRES.getJdbcUrl(), POSTGRES.getUsername(), POSTGRES.getPassword());
        Statement statement = connection.createStatement()) {
        statement.execute("DELETE FROM app_users WHERE id = 3");
      }

      BargeMigrationProperties properties = context.getBean(BargeMigrationProperties.class);
      properties.setResumeEnabled(true);
      runner.run("app_users");

      assertThat(count(target, "app_users")).isEqualTo(4);
    }
  }

  private long count(DataSource dataSource, String table) throws Exception {
    try (
      Connection connection = dataSource.getConnection();
      Statement statement = connection.createStatement();
      var resultSet = statement.executeQuery("SELECT COUNT(*) FROM " + table)) {
      resultSet.next();

      return resultSet.getLong(1);
    }
  }
}
