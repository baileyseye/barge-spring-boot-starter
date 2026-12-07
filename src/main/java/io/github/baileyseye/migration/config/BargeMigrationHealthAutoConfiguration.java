package io.github.baileyseye.migration.config;

import io.github.baileyseye.migration.health.MigrationHealthIndicator;
import io.github.baileyseye.migration.job.MigrationRunner;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.health.contributor.HealthIndicator;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.context.annotation.Bean;
import org.springframework.jdbc.core.JdbcTemplate;

/**
 * Optional Actuator health indicator.
 *
 * <p>Active when Actuator and the migration starter are both enabled.
 */
@AutoConfiguration(after = BargeMigrationAutoConfiguration.class)
@ConditionalOnClass(HealthIndicator.class)
@ConditionalOnBean(MigrationRunner.class)
public class BargeMigrationHealthAutoConfiguration {

  @Bean
  @ConditionalOnMissingBean(name = "bargeMigrationHealthIndicator")
  public HealthIndicator bargeMigrationHealthIndicator(
    @Qualifier("oracleSourceJdbcTemplate") JdbcTemplate sourceJdbcTemplate,
    @Qualifier("bargeTargetJdbcTemplate") JdbcTemplate targetJdbcTemplate) {
    return new MigrationHealthIndicator(sourceJdbcTemplate, targetJdbcTemplate);
  }
}
