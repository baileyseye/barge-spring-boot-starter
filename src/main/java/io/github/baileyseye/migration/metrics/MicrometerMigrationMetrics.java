package io.github.baileyseye.migration.metrics;

import io.github.baileyseye.migration.core.model.MigrationReport;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import java.time.Duration;

/** Micrometer-backed metrics; only loaded when a {@link MeterRegistry} is available. */
public class MicrometerMigrationMetrics implements MigrationMetrics {

  private final Counter jobsSucceeded;
  private final Counter jobsFailed;
  private final Counter jobsCancelled;
  private final Counter rowsLoaded;
  private final Timer jobDuration;

  public MicrometerMigrationMetrics(MeterRegistry registry) {
    jobsSucceeded = Counter.builder("barge.migration.jobs")
      .tag("status", "SUCCEEDED")
      .description("Completed Barge migration jobs")
      .register(registry);
    jobsFailed = Counter.builder("barge.migration.jobs")
      .tag("status", "FAILED")
      .description("Failed Barge migration jobs")
      .register(registry);
    jobsCancelled = Counter.builder("barge.migration.jobs")
      .tag("status", "CANCELLED")
      .description("Cancelled Barge migration jobs")
      .register(registry);
    rowsLoaded = Counter.builder("barge.migration.rows.loaded")
      .description("Rows loaded by Barge migrations")
      .register(registry);
    jobDuration = Timer.builder("barge.migration.duration")
      .description("Duration of successful Barge migration jobs")
      .register(registry);
  }

  @Override
  public void success(MigrationReport report) {
    jobsSucceeded.increment();
    rowsLoaded.increment(report.rowsLoaded());

    if (report.startedAt() != null && report.finishedAt() != null) {
      jobDuration.record(Duration.between(report.startedAt(), report.finishedAt()));
    }
  }

  @Override
  public void failure() {
    jobsFailed.increment();
  }

  @Override
  public void cancelled() {
    jobsCancelled.increment();
  }
}
