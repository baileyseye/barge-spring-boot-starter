package io.github.baileyseye.migration.config;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import io.github.baileyseye.migration.core.model.MigrationReport;
import io.github.baileyseye.migration.job.MigrationRunner;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.Test;

class MigrationStartupListenerTest {

  private final MigrationRunner runner = mock(MigrationRunner.class);
  private final BargeMigrationProperties properties = new BargeMigrationProperties();
  private final MigrationStartupListener listener = new MigrationStartupListener(runner, properties);

  @Test
  void successfulReportWithoutPassedValidationIsNotSuccessful() {
    MigrationReport report = report("SUCCEEDED", false);

    assertThat(MigrationStartupListener.isSuccessful(report)).isFalse();
  }

  @Test
  void successfulValidatedReportIsSuccessful() {
    MigrationReport report = report("SUCCEEDED", true);

    assertThat(MigrationStartupListener.isSuccessful(report)).isTrue();
  }

  @Test
  void failedReportIsNotSuccessful() {
    MigrationReport report = report("FAILED", true);

    assertThat(MigrationStartupListener.isSuccessful(report)).isFalse();
  }

  @Test
  void destroyCancelsAndWaitsForActiveJobsInOneShotMode() {
    properties.getRunOnStartup().setExitAfterCompletion(true);
    properties.setShutdownTimeoutSeconds(5);
    when(runner.awaitActiveJobs(any(Duration.class))).thenReturn(true);

    listener.destroy();

    verify(runner).cancelActiveJobs();
    verify(runner).awaitActiveJobs(Duration.ofSeconds(5));
  }

  @Test
  void destroyDoesNothingWhenTheAppRunsInBackgroundMode() {
    properties.getRunOnStartup().setExitAfterCompletion(false);

    listener.destroy();

    verifyNoInteractions(runner);
  }

  private MigrationReport report(String status, boolean validated) {
    return new MigrationReport(
      "job", "initial-load", status, Instant.now(), Instant.now(), 10, validated, List.of(), null);
  }
}
