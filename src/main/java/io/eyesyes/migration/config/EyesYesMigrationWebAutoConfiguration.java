package io.eyesyes.migration.config;

import io.eyesyes.migration.core.metadata.MetadataProvider;
import io.eyesyes.migration.job.MigrationRunner;
import io.eyesyes.migration.web.MigrationController;
import io.eyesyes.migration.web.MigrationExceptionHandler;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication;
import org.springframework.context.annotation.Bean;
import org.springframework.web.bind.annotation.RestController;

/** Optional REST layer, enabled with {@code eyesyes.migration.web.enabled=true}. */
@AutoConfiguration(after = EyesYesOracleMigrationAutoConfiguration.class)
@ConditionalOnClass(RestController.class)
@ConditionalOnWebApplication(type = ConditionalOnWebApplication.Type.SERVLET)
@ConditionalOnProperty(prefix = "eyesyes.migration.web", name = "enabled", havingValue = "true")
@ConditionalOnBean(MigrationRunner.class)
public class EyesYesMigrationWebAutoConfiguration {

  @Bean
  @ConditionalOnMissingBean
  public MigrationController eyesyesMigrationController(
    MigrationRunner runner,
    MetadataProvider metadataProvider
  ) {
    return new MigrationController(runner, metadataProvider);
  }

  @Bean
  @ConditionalOnMissingBean
  public MigrationExceptionHandler eyesyesMigrationExceptionHandler() {
    return new MigrationExceptionHandler();
  }
}
