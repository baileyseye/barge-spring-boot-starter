package io.github.baileyseye.migration.config;

import io.github.baileyseye.migration.core.exception.TargetAccessException;
import io.github.baileyseye.migration.job.MigrationAuditRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;

/** Creates the audit table at startup. Failures are logged so a temporary DB outage does not stop the app. */
public class MigrationAuditBootstrap implements ApplicationRunner {

  private static final Logger log = LoggerFactory.getLogger(MigrationAuditBootstrap.class);

  private final MigrationAuditRepository repository;

  public MigrationAuditBootstrap(MigrationAuditRepository repository) {
    this.repository = repository;
  }

  @Override
  public void run(ApplicationArguments args) {
    try {
      repository.ensureTable();
      log.info("Migration audit table is ready");
    } catch (TargetAccessException exception) {
      log.warn("Unable to create the migration audit table at startup; "
        + "it will be created lazily on the first run: {}", exception.getMessage());
    }
  }
}
