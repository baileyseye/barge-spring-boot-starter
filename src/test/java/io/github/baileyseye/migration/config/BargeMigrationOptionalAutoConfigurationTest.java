package io.github.baileyseye.migration.config;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.baileyseye.migration.job.MigrationRunner;
import io.github.baileyseye.migration.metrics.MigrationMetrics;
import org.junit.jupiter.api.Test;
import org.springframework.boot.health.contributor.HealthIndicator;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

class BargeMigrationOptionalAutoConfigurationTest {

  private final ApplicationContextRunner contextRunner = new ApplicationContextRunner()
    .withConfiguration(AutoConfigurations.of(
      BargeMigrationHealthAutoConfiguration.class,
      BargeMigrationMetricsAutoConfiguration.class))
    .withPropertyValues("barge.migration.enabled=false");

  @Test
  void optionalBeansBackOffWhenStarterIsDisabled() {
    contextRunner.run(context -> {
      assertThat(context).hasNotFailed();
      assertThat(context).doesNotHaveBean(MigrationRunner.class);
      assertThat(context).doesNotHaveBean(HealthIndicator.class);
      assertThat(context).doesNotHaveBean(MigrationMetrics.class);
    });
  }
}
