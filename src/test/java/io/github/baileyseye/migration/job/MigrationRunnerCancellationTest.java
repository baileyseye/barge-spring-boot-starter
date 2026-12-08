package io.github.baileyseye.migration.job;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import io.github.baileyseye.migration.core.MigrationEngine;
import io.github.baileyseye.migration.core.exception.MigrationCancelledException;
import io.github.baileyseye.migration.metrics.MigrationMetrics;
import java.time.Duration;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import java.util.concurrent.locks.LockSupport;
import org.junit.jupiter.api.Test;
import org.springframework.core.task.TaskExecutor;

class MigrationRunnerCancellationTest {

  private final MigrationEngine engine = mock(MigrationEngine.class);
  private final MigrationAuditRepository auditRepository = mock(MigrationAuditRepository.class);
  private final TaskExecutor jobExecutor = mock(TaskExecutor.class);
  private final MigrationRunner runner = new MigrationRunner(
    engine, auditRepository, jobExecutor, MigrationMetrics.noop());

  @Test
  void cancelsActiveJobsAndWaitsForThemToFinish() throws Exception {
    CountDownLatch started = new CountDownLatch(1);
    when(engine.migrate(anyString(), any(), any(MigrationJobState.class))).thenAnswer(invocation -> {
      MigrationJobState state = invocation.getArgument(2);
      started.countDown();

      while (true) {
        state.checkCancelled();
        LockSupport.parkNanos(1_000_000L);
      }
    });

    AtomicReference<Throwable> failure = new AtomicReference<>();
    Thread worker = new Thread(() -> {
      try {
        runner.runAll();
      } catch (RuntimeException exception) {
        failure.set(exception);
      }
    }, "migration-runner-test");
    worker.start();

    try {
      assertThat(started.await(5, TimeUnit.SECONDS)).isTrue();

      runner.cancelActiveJobs();

      assertThat(runner.awaitActiveJobs(Duration.ofSeconds(2))).isTrue();
      worker.join(2_000);
      assertThat(worker.isAlive()).isFalse();
      assertThat(failure.get()).isInstanceOf(MigrationCancelledException.class);
    } finally {
      worker.interrupt();
      worker.join(1_000);
    }
  }
}
