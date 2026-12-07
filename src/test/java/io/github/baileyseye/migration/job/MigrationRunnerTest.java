package io.github.baileyseye.migration.job;

import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;

import io.github.baileyseye.migration.core.MigrationEngine;
import io.github.baileyseye.migration.core.exception.MigrationConflictException;
import io.github.baileyseye.migration.metrics.MigrationMetrics;
import java.util.concurrent.RejectedExecutionException;
import org.junit.jupiter.api.Test;
import org.springframework.core.task.TaskExecutor;

class MigrationRunnerTest {

  private final MigrationEngine engine = mock(MigrationEngine.class);
  private final MigrationAuditRepository auditRepository = mock(MigrationAuditRepository.class);
  private final TaskExecutor jobExecutor = mock(TaskExecutor.class);
  private final MigrationRunner runner = new MigrationRunner(
    engine, auditRepository, jobExecutor, MigrationMetrics.noop());

  @Test
  void reportsAFullExecutorQueueAsAMigrationConflict() {
    doThrow(new RejectedExecutionException("full")).when(jobExecutor).execute(any());

    assertThatThrownBy(() -> runner.runAsync())
      .isInstanceOf(MigrationConflictException.class)
      .hasMessageContaining("queue is full");
  }
}
