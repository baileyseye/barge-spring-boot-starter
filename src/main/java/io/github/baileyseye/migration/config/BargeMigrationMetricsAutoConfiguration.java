package io.github.baileyseye.migration.config;

import io.github.baileyseye.migration.job.MigrationRunner;
import io.github.baileyseye.migration.metrics.MicrometerMigrationMetrics;
import io.github.baileyseye.migration.metrics.MigrationMetrics;
import io.micrometer.core.instrument.MeterRegistry;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.context.annotation.Bean;

/**
 * Optional Micrometer metrics.
 *
 * <p>Active when Micrometer is on the classpath and the migration starter is enabled. The metrics
 * sink is a no-op when no {@link MeterRegistry} bean is available.
 */
@AutoConfiguration(after = BargeMigrationAutoConfiguration.class)
@ConditionalOnClass(MeterRegistry.class)
@ConditionalOnBean(MigrationRunner.class)
public class BargeMigrationMetricsAutoConfiguration {

  @Bean
  @ConditionalOnMissingBean
  public MigrationMetrics migrationMetrics(ObjectProvider<MeterRegistry> registryProvider) {
    MeterRegistry registry = registryProvider.getIfAvailable();

    return registry == null ? MigrationMetrics.noop() : new MicrometerMigrationMetrics(registry);
  }
}
