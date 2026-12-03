package io.github.baileyseye.migration.config;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

import io.github.baileyseye.migration.core.writer.CopyValueFormatter;
import io.github.baileyseye.migration.core.writer.TargetWriter;
import io.github.baileyseye.migration.job.MigrationRunner;
import javax.sql.DataSource;
import org.junit.jupiter.api.Test;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.autoconfigure.jdbc.DataSourceAutoConfiguration;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

class BargeMigrationAutoConfigurationTest {

  private final ApplicationContextRunner contextRunner = new ApplicationContextRunner()
    .withConfiguration(AutoConfigurations.of(BargeMigrationAutoConfiguration.class))
    .withUserConfiguration(TargetDataSourceConfiguration.class)
    .withPropertyValues(
      "barge.migration.source.url=jdbc:oracle:thin:@//localhost:1521/FREEPDB1",
      "barge.migration.source.username=app",
      "barge.migration.source.password=secret",
      "barge.migration.bootstrap.enabled=false");

  @Test
  void createsTheMigrationRunnerFromMinimalSourceConfiguration() {
    contextRunner.run(context -> {
      assertThat(context).hasNotFailed();
      assertThat(context).hasSingleBean(MigrationRunner.class);
      assertThat(context).hasBean("oracleSourceDataSource");
      assertThat(context).hasBean("oracleSourceJdbcTemplate");
      assertThat(context).hasBean("bargeTargetJdbcTemplate");
      assertThat(context).doesNotHaveBean("migrationStartupListener");
    });
  }

  @Test
  void reusesTheApplicationDataSourceFromSpringDatasource() {
    new ApplicationContextRunner()
      .withConfiguration(AutoConfigurations.of(
        DataSourceAutoConfiguration.class,
        BargeMigrationAutoConfiguration.class))
      .withPropertyValues(
        "spring.datasource.url=jdbc:postgresql://localhost:5432/app",
        "spring.datasource.username=postgres",
        "spring.datasource.password=postgres",
        "barge.migration.source.url=jdbc:oracle:thin:@//localhost:1521/FREEPDB1",
        "barge.migration.source.username=app",
        "barge.migration.source.password=secret",
        "barge.migration.bootstrap.enabled=false")
      .run(context -> {
        assertThat(context).hasNotFailed();
        assertThat(context).hasBean("dataSource");
        assertThat(context.getBean("bargeTargetDataSource"))
          .isSameAs(context.getBean("dataSource"));
      });
  }

  @Test
  void backsOffWhenUserProvidesTheirOwnTargetWriter() {
    contextRunner.withUserConfiguration(CustomWriterConfiguration.class).run(context -> {
      assertThat(context).hasNotFailed();
      assertThat(context).hasSingleBean(TargetWriter.class);
      assertThat(context).getBean(TargetWriter.class).isSameAs(CustomWriterConfiguration.WRITER);
    });
  }

  @Test
  void starterCanBeDisabledEntirely() {
    contextRunner.withPropertyValues("barge.migration.enabled=false").run(context -> {
      assertThat(context).doesNotHaveBean(MigrationRunner.class);
      assertThat(context).doesNotHaveBean(CopyValueFormatter.class);
    });
  }

  @Test
  void failsWithAClearMessageWhenSourceUrlIsMissing() {
    contextRunner
      .withPropertyValues("barge.migration.source.url=")
      .run(context -> {
        assertThat(context).hasFailed();
        assertThat(context.getStartupFailure())
          .hasRootCauseMessage(
            "barge.migration.source.url is required. Set it to an Oracle JDBC URL, for example "
              + "jdbc:oracle:thin:@//localhost:1521/FREEPDB1");
      });
  }

  @Configuration(proxyBeanMethods = false)
  static class TargetDataSourceConfiguration {

    @Bean(name = "applicationDataSource")
    DataSource applicationDataSource() {
      return mock(DataSource.class);
    }
  }

  @Configuration(proxyBeanMethods = false)
  static class CustomWriterConfiguration {

    static final TargetWriter WRITER = mock(TargetWriter.class);

    @Bean
    TargetWriter customTargetWriter() {
      return WRITER;
    }
  }
}
