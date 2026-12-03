package io.eyesyes.migration.config;

import io.eyesyes.migration.job.MigrationRunner;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.ApplicationListener;

/** Optionally starts an asynchronous migration as soon as the host application is ready. */
public class MigrationStartupListener implements ApplicationListener<ApplicationReadyEvent> {

  private static final Logger log = LoggerFactory.getLogger(MigrationStartupListener.class);

  private final MigrationRunner runner;
  private final EyesYesMigrationProperties properties;

  public MigrationStartupListener(MigrationRunner runner, EyesYesMigrationProperties properties) {
    this.runner = runner;
    this.properties = properties;
  }

  @Override
  public void onApplicationEvent(ApplicationReadyEvent event) {
    if (!properties.getRunOnStartup().isEnabled()) {
      return;
    }

    String table = properties.getRunOnStartup().getTable();
    String jobId = table == null || table.isBlank()
      ? runner.runAsync()
      : runner.runAsync(table);
    log.info("EyesYes migration started on application ready: jobId={}", jobId);
  }
}
