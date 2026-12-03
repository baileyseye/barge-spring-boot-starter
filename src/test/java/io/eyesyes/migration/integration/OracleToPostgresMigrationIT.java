package io.eyesyes.migration.integration;

import static org.assertj.core.api.Assertions.assertThat;

import io.eyesyes.migration.config.EyesYesMigrationProperties;
import io.eyesyes.migration.config.EyesYesOracleMigrationAutoConfiguration;
import io.eyesyes.migration.core.model.MigrationReport;
import io.eyesyes.migration.job.MigrationRunner;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.Statement;
import javax.sql.DataSource;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.core.env.MapPropertySource;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.testcontainers.containers.OracleContainer;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

/** End-to-end Oracle XE to PostgreSQL migration, including resume. */
@Tag("integration")
@Testcontainers(disabledWithoutDocker = true)
class OracleToPostgresMigrationIT {

  @Container
  static final OracleContainer ORACLE = new OracleContainer("gvenzl/oracle-xe:21-slim-faststart");

  @Container
  static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("postgres:16-alpine");

  @BeforeAll
  static void prepareSchemas() throws Exception {
    try (Connection connection = DriverManager.getConnection(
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
    }

    try (Connection connection = DriverManager.getConnection(
      POSTGRES.getJdbcUrl(), POSTGRES.getUsername(), POSTGRES.getPassword());
         Statement statement = connection.createStatement()) {
      statement.execute("CREATE TABLE app_users ("
        + "id BIGINT PRIMARY KEY, name VARCHAR(100), created_at TIMESTAMP)");
      statement.execute("CREATE TABLE app_orders ("
        + "id BIGINT PRIMARY KEY, user_id BIGINT, amount NUMERIC(12,2))");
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
      context.registerBean(EyesYesOracleMigrationAutoConfiguration.class);
      context.getEnvironment().getPropertySources().addFirst(new MapPropertySource("test", java.util.Map.of(
        "eyesyes.migration.source.url", ORACLE.getJdbcUrl(),
        "eyesyes.migration.source.username", ORACLE.getUsername(),
        "eyesyes.migration.source.password", ORACLE.getPassword(),
        "eyesyes.migration.target.datasource-bean-name", "applicationDataSource",
        "eyesyes.migration.include-tables[0]", "app_users",
        "eyesyes.migration.include-tables[1]", "app_orders",
        "eyesyes.migration.chunk-size", "2",
        "eyesyes.migration.analyze-after-load", "false"
      )));
      context.refresh();

      MigrationRunner runner = context.getBean(MigrationRunner.class);
      MigrationReport report = runner.runAll();

      assertThat(report.status()).isEqualTo("SUCCEEDED");
      assertThat(report.validated()).isTrue();
      assertThat(report.rowsLoaded()).isEqualTo(5);
      assertThat(count(target, "app_users")).isEqualTo(3);
      assertThat(count(target, "app_orders")).isEqualTo(2);

      try (Connection connection = DriverManager.getConnection(
        ORACLE.getJdbcUrl(), ORACLE.getUsername(), ORACLE.getPassword());
           Statement statement = connection.createStatement()) {
        statement.execute("INSERT INTO app_users (id, name, created_at) VALUES (4, 'Dave', DATE '2026-01-04')");
      }

      try (Connection connection = DriverManager.getConnection(
        POSTGRES.getJdbcUrl(), POSTGRES.getUsername(), POSTGRES.getPassword());
           Statement statement = connection.createStatement()) {
        statement.execute("DELETE FROM app_users WHERE id = 3");
      }

      EyesYesMigrationProperties properties = context.getBean(EyesYesMigrationProperties.class);
      properties.setResumeEnabled(true);
      runner.run("app_users");

      assertThat(count(target, "app_users")).isEqualTo(4);
    }
  }

  private long count(DataSource dataSource, String table) throws Exception {
    try (Connection connection = dataSource.getConnection();
         Statement statement = connection.createStatement();
         var resultSet = statement.executeQuery("SELECT COUNT(*) FROM " + table)) {
      resultSet.next();
      return resultSet.getLong(1);
    }
  }
}
