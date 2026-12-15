package smoke;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.baileyseye.migration.config.BargeMigrationAutoConfiguration;
import io.github.baileyseye.migration.job.MigrationRunner;
import javax.sql.DataSource;
import org.junit.jupiter.api.Test;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

class ConsumerSmokeTest {

  @Test
  void starterAutoConfiguresFromThePublishedArtifactWithoutOptionalIntegrations() {
    new ApplicationContextRunner()
      .withConfiguration(AutoConfigurations.of(BargeMigrationAutoConfiguration.class))
      .withUserConfiguration(DataSourceConfiguration.class)
      .withPropertyValues(
        "barge.migration.source.url=jdbc:oracle:thin:@//localhost:1521/FREEPDB1",
        "barge.migration.source.username=app",
        "barge.migration.source.password=secret",
        "barge.migration.bootstrap.enabled=false")
      .run(context -> {
        assertThat(context).hasNotFailed();
        assertThat(context).hasSingleBean(MigrationRunner.class);
        assertThat(context).hasBean("oracleSourceJdbcTemplate");
        assertThat(context).hasBean("bargeTargetJdbcTemplate");
      });
  }

  @Configuration(proxyBeanMethods = false)
  static class DataSourceConfiguration {

    @Bean(name = "applicationDataSource")
    DataSource applicationDataSource() {
      return new DriverManagerDataSource(
        "jdbc:postgresql://localhost:5432/app", "postgres", "postgres");
    }

    @Bean(name = "oracleSourceDataSource")
    DataSource oracleSourceDataSource() {
      return new DriverManagerDataSource(
        "jdbc:oracle:thin:@//localhost:1521/FREEPDB1", "app", "secret");
    }
  }
}
