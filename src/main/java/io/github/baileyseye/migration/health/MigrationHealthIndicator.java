package io.github.baileyseye.migration.health;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.health.contributor.Health;
import org.springframework.boot.health.contributor.HealthIndicator;
import org.springframework.jdbc.core.JdbcTemplate;

/** Optional Actuator health indicator for Oracle source and PostgreSQL target connectivity. */
public class MigrationHealthIndicator implements HealthIndicator {

  private static final Logger log = LoggerFactory.getLogger(MigrationHealthIndicator.class);

  private final JdbcTemplate sourceJdbcTemplate;
  private final JdbcTemplate targetJdbcTemplate;

  public MigrationHealthIndicator(
    JdbcTemplate sourceJdbcTemplate,
    JdbcTemplate targetJdbcTemplate) {
    this.sourceJdbcTemplate = sourceJdbcTemplate;
    this.targetJdbcTemplate = targetJdbcTemplate;
  }

  @Override
  public Health health() {
    try {
      sourceJdbcTemplate.queryForObject("SELECT 1 FROM DUAL", Integer.class);
    } catch (RuntimeException exception) {
      log.debug("Oracle source health check failed", exception);

      return Health.down()
        .withDetail("oracle", "DOWN")
        .withDetail("oracleError", exception.getMessage())
        .build();
    }

    try {
      targetJdbcTemplate.queryForObject("SELECT 1", Integer.class);
    } catch (RuntimeException exception) {
      log.debug("PostgreSQL target health check failed", exception);

      return Health.down()
        .withDetail("oracle", "UP")
        .withDetail("postgres", "DOWN")
        .withDetail("postgresError", exception.getMessage())
        .build();
    }

    return Health.up()
      .withDetail("oracle", "UP")
      .withDetail("postgres", "UP")
      .build();
  }
}
