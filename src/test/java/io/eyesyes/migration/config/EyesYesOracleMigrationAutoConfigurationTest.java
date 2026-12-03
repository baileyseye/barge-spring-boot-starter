package io.eyesyes.migration.config;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

import io.eyesyes.migration.core.writer.CopyValueFormatter;
import io.eyesyes.migration.core.writer.TargetWriter;
import io.eyesyes.migration.job.MigrationRunner;
import javax.sql.DataSource;
import org.junit.jupiter.api.Test;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

class EyesYesOracleMigrationAutoConfigurationTest {

  private final ApplicationContextRunner contextRunner = new ApplicationContextRunner()
    .withConfiguration(AutoConfigurations.of(EyesYesOracleMigrationAutoConfiguration.class))
    .withUserConfiguration(TargetDataSourceConfiguration.class)
    .withPropertyValues(
      "eyesyes.migration.source.url=jdbc:oracle:thin:@//localhost:1521/FREEPDB1",
      "eyesyes.migration.source.username=app",
      "eyesyes.migration.source.password=secret",
      "eyesyes.migration.bootstrap.enabled=false");

  @Test
  void createsTheMigrationRunnerFromMinimalSourceConfiguration() {
    contextRunner.run(context -> {
      assertThat(context).hasNotFailed();
      assertThat(context).hasSingleBean(MigrationRunner.class);
      assertThat(context).hasBean("oracleSourceDataSource");
      assertThat(context).hasBean("oracleSourceJdbcTemplate");
      assertThat(context).hasBean("eyesyesTargetJdbcTemplate");
      assertThat(context).doesNotHaveBean("migrationStartupListener");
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
    contextRunner.withPropertyValues("eyesyes.migration.enabled=false").run(context -> {
      assertThat(context).doesNotHaveBean(MigrationRunner.class);
      assertThat(context).doesNotHaveBean(CopyValueFormatter.class);
    });
  }

  @Test
  void failsWithAClearMessageWhenSourceUrlIsMissing() {
    contextRunner
      .withPropertyValues("eyesyes.migration.source.url=")
      .run(context -> {
        assertThat(context).hasFailed();
        assertThat(context.getStartupFailure())
          .hasRootCauseMessage(
            "eyesyes.migration.source.url is required. Set it to an Oracle JDBC URL, for example "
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
