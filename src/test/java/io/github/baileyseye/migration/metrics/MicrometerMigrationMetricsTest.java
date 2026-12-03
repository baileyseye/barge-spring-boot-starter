package io.github.baileyseye.migration.metrics;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.baileyseye.migration.core.model.MigrationReport;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.Test;

class MicrometerMigrationMetricsTest {

  private final SimpleMeterRegistry registry = new SimpleMeterRegistry();
  private final MigrationMetrics metrics = new MicrometerMigrationMetrics(registry);

  @Test
  void recordsSuccessfulJobsRowsAndDuration() {
    Instant started = Instant.parse("2026-01-01T00:00:00Z");
    MigrationReport report = new MigrationReport(
      "job-1", "initial-load", "SUCCEEDED", started, started.plusSeconds(2), 5, true,
      List.of(), null);

    metrics.success(report);

    assertThat(registry.get("barge.migration.jobs")
      .tag("status", "SUCCEEDED").counter().count()).isEqualTo(1);
    assertThat(registry.get("barge.migration.rows.loaded").counter().count()).isEqualTo(5);
    assertThat(registry.get("barge.migration.duration").timer().count()).isEqualTo(1);
  }

  @Test
  void recordsFailureAndCancellation() {
    metrics.failure();
    metrics.cancelled();

    assertThat(registry.get("barge.migration.jobs")
      .tag("status", "FAILED").counter().count()).isEqualTo(1);
    assertThat(registry.get("barge.migration.jobs")
      .tag("status", "CANCELLED").counter().count()).isEqualTo(1);
  }
}
