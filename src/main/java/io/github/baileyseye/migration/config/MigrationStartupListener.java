package io.github.baileyseye.migration.config;

import io.github.baileyseye.migration.core.model.MigrationReport;
import io.github.baileyseye.migration.job.MigrationRunner;
import java.time.Duration;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.DisposableBean;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.ApplicationListener;
import org.springframework.context.ConfigurableApplicationContext;

/**
 * Starts a migration when the host application is ready.
 *
 * <p>By default the job runs asynchronously. With {@code run-on-startup.exit-after-completion=true}
 * it runs synchronously and terminates the JVM with 0/1, which is suitable for one-shot Jobs.
 */
public class MigrationStartupListener
  implements ApplicationListener<ApplicationReadyEvent>, DisposableBean {

  private static final Logger log = LoggerFactory.getLogger(MigrationStartupListener.class);

  private final MigrationRunner runner;
  private final BargeMigrationProperties properties;

  public MigrationStartupListener(MigrationRunner runner, BargeMigrationProperties properties) {
    this.runner = runner;
    this.properties = properties;
  }

  @Override
  public void onApplicationEvent(ApplicationReadyEvent event) {
    if (!properties.getRunOnStartup().isEnabled()) {
      return;
    }

    String table = properties.getRunOnStartup().getTable();

    if (properties.getRunOnStartup().isExitAfterCompletion()) {
      runAndExit(event.getApplicationContext(), table);

      return;
    }

    String jobId = table == null || table.isBlank()
      ? runner.runAsync()
      : runner.runAsync(table);
    log.info("Barge migration started on application ready: jobId={}", jobId);
  }

  /** One-shot mode for Jobs/CI: run synchronously, close the context and exit with 0/1. */
  private void runAndExit(ConfigurableApplicationContext context, String table) {
    int exitCode = 1;

    try {
      MigrationReport report = table == null || table.isBlank()
        ? runner.runAll()
        : runner.run(table);
      boolean ok = isSuccessful(report);
      exitCode = ok ? 0 : 1;
      log.info("Barge one-shot migration finished: status={}, rows={}, validated={}, exitCode={}",
        report.status(), report.rowsLoaded(), report.validated(), exitCode);
    } catch (RuntimeException exception) {
      log.error("Barge one-shot migration failed", exception);
    }

    int code = exitCode;
    SpringApplication.exit(context, () -> code);
    System.exit(code);
  }

  /** One-shot mode exits with 0 only when the job succeeded and validation passed. */
  static boolean isSuccessful(MigrationReport report) {
    return "SUCCEEDED".equals(report.status()) && report.validated();
  }

  @Override
  public void destroy() {
    if (!properties.getRunOnStartup().isExitAfterCompletion()) {
      return;
    }

    runner.cancelActiveJobs();
    int timeoutSeconds = Math.max(properties.getShutdownTimeoutSeconds(), 0);
    boolean stopped = runner.awaitActiveJobs(Duration.ofSeconds(timeoutSeconds));

    if (!stopped) {
      log.warn("Barge one-shot migration did not stop within {} second(s); "
        + "the process will exit and an interrupted load must be resumed", timeoutSeconds);
    }
  }
}
