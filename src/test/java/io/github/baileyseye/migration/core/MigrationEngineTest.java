package io.github.baileyseye.migration.core;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import io.github.baileyseye.migration.config.BargeMigrationProperties;
import io.github.baileyseye.migration.core.exception.MigrationCancelledException;
import io.github.baileyseye.migration.core.exception.MigrationConfigurationException;
import io.github.baileyseye.migration.core.exception.MigrationConflictException;
import io.github.baileyseye.migration.core.exception.MigrationException;
import io.github.baileyseye.migration.core.exception.MigrationValidationException;
import io.github.baileyseye.migration.core.guard.OracleSourceGuard;
import io.github.baileyseye.migration.core.load.RangeTableLoader;
import io.github.baileyseye.migration.core.model.ColumnPlan;
import io.github.baileyseye.migration.core.model.MigrationReport;
import io.github.baileyseye.migration.core.model.TablePlan;
import io.github.baileyseye.migration.core.plan.TablePlanner;
import io.github.baileyseye.migration.core.reader.RowChunk;
import io.github.baileyseye.migration.core.reader.RowReader;
import io.github.baileyseye.migration.core.retry.ChunkRetryExecutor;
import io.github.baileyseye.migration.core.script.SqlScriptRunner;
import io.github.baileyseye.migration.core.validate.MigrationValidator;
import io.github.baileyseye.migration.core.writer.TargetWriter;
import io.github.baileyseye.migration.job.MigrationAuditRepository;
import io.github.baileyseye.migration.job.MigrationJobState;
import java.util.List;
import java.util.Map;
import java.util.OptionalLong;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.InOrder;
import org.springframework.dao.TransientDataAccessResourceException;
import org.springframework.transaction.TransactionStatus;
import org.springframework.transaction.support.TransactionCallback;
import org.springframework.transaction.support.TransactionTemplate;

class MigrationEngineTest {

  private final BargeMigrationProperties properties = new BargeMigrationProperties();
  private final TablePlanner planner = mock(TablePlanner.class);
  private final RowReader rowReader = mock(RowReader.class);
  private final TargetWriter targetWriter = mock(TargetWriter.class);
  private final MigrationValidator validator = mock(MigrationValidator.class);
  private final MigrationAuditRepository auditRepository = mock(MigrationAuditRepository.class);
  private final OracleSourceGuard sourceGuard = mock(OracleSourceGuard.class);
  private final SqlScriptRunner sqlScriptRunner = mock(SqlScriptRunner.class);
  private final RangeTableLoader rangeTableLoader = mock(RangeTableLoader.class);
  private final TransactionTemplate transactionTemplate = mock(TransactionTemplate.class);
  private final MigrationJobState state = mock(MigrationJobState.class);
  private final TargetWriter.AdvisoryLock advisoryLock = mock(TargetWriter.AdvisoryLock.class);

  private final TablePlan plan = new TablePlan(
    "src", "app_users", List.of(new ColumnPlan("ID", "id", "BIGINT")), null, null);

  private MigrationEngine engine;

  @BeforeEach
  void setUp() {
    engine = new MigrationEngine(properties, planner, rowReader, targetWriter, validator,
      auditRepository, new ChunkRetryExecutor(properties), transactionTemplate, sourceGuard,
      sqlScriptRunner, rangeTableLoader);

    when(planner.buildPlans(any())).thenReturn(List.of(plan));
    when(sourceGuard.capture()).thenReturn(new OracleSourceGuard.Snapshot(0, null));
    when(targetWriter.tryLock(anyLong())).thenReturn(advisoryLock);
    when(targetWriter.isEmpty(anyString())).thenReturn(true);
    when(validator.validate(anyList())).thenReturn(List.of());
    when(state.getTablesTotal()).thenReturn(1);
    when(state.getTablesCompleted()).thenReturn(0);
  }

  @Test
  void doesNotClaimValidationRanForAnEmptyPlanWhenAllowed() {
    properties.setFailOnEmptyPlan(false);
    when(planner.buildPlans(any())).thenReturn(List.of());

    MigrationReport report = engine.migrate("job-1", null, state);

    assertThat(report.validated()).isFalse();
    assertThat(report.tables()).isEmpty();
    verify(validator, never()).validate(anyList());
  }

  @Test
  void failsAnEmptyPlanByDefault() {
    when(planner.buildPlans(any())).thenReturn(List.of());

    assertThatThrownBy(() -> engine.migrate("job-1", null, state))
      .isInstanceOf(MigrationConfigurationException.class)
      .hasMessageContaining("no tables to load");
  }

  @Test
  void completesTheTableInAuditBeforeTheFinalProgressWrite() {
    engine.migrate("job-1", null, state);

    InOrder order = inOrder(auditRepository, state);
    order.verify(auditRepository).updateProgress(
      anyString(), anyString(), anyInt(), anyInt(), anyLong());
    order.verify(state).tableCompleted();
    order.verify(auditRepository).updateProgress(
      anyString(), anyString(), anyInt(), anyInt(), anyLong());
  }

  @Test
  void doesNotTouchTheTargetWhenCancelledBeforeStart() {
    properties.setTruncateBeforeLoad(true);
    properties.setPreLoadSql("classpath:pre.sql");
    doThrow(new MigrationCancelledException("cancelled")).when(state).checkCancelled();

    assertThatThrownBy(() -> engine.migrate("job-1", null, state))
      .isInstanceOf(MigrationCancelledException.class);

    verify(targetWriter, never()).tryLock(anyLong());
    verify(sqlScriptRunner, never()).runPreLoad(any());
    verify(targetWriter, never()).truncate(anyList());
  }

  @Test
  void doesNotTruncateWhenCancelledAfterPreLoad() {
    properties.setTruncateBeforeLoad(true);
    properties.setPreLoadSql("classpath:pre.sql");
    AtomicInteger checks = new AtomicInteger();
    doAnswer(invocation -> {
      if (checks.incrementAndGet() >= 4) {
        throw new MigrationCancelledException("cancelled");
      }

      return null;
    }).when(state).checkCancelled();

    assertThatThrownBy(() -> engine.migrate("job-1", null, state))
      .isInstanceOf(MigrationCancelledException.class);

    verify(sqlScriptRunner).runPreLoad("classpath:pre.sql");
    verify(targetWriter, never()).truncate(anyList());
  }

  @Test
  void runsPhasesInDowntimeOrder() {
    properties.setVacuumAfterLoad(true);
    properties.setTruncateBeforeLoad(true);
    properties.setPreLoadSql("classpath:pre.sql");
    properties.setPostLoadSql("classpath:post.sql");

    engine.migrate("job-1", null, state);

    InOrder order = inOrder(state);
    order.verify(state).phase("PLANNING");
    order.verify(state).phase("PREPARE_TARGET");
    order.verify(state).phase("PRE_LOAD_SQL");
    order.verify(state).phase("TRUNCATE_TARGET");
    order.verify(state).phase("LOADING");
    order.verify(state).phase("POST_LOAD_SQL");
    order.verify(state).phase("VALIDATING");
    order.verify(state).phase("VACUUM");

    verify(sqlScriptRunner).runPreLoad("classpath:pre.sql");
    verify(sqlScriptRunner).runPostLoad("classpath:post.sql");
    verify(targetWriter).vacuum("app_users");
  }

  @Test
  void doesNotRunPreLoadWhenTargetStateIsInvalid() {
    when(targetWriter.isEmpty("app_users")).thenReturn(false);
    properties.setPreLoadSql("classpath:pre.sql");

    assertThatThrownBy(() -> engine.migrate("job-1", null, state))
      .isInstanceOf(MigrationConflictException.class)
      .hasMessageContaining("not empty");

    verify(sqlScriptRunner, never()).runPreLoad(any());
  }

  @Test
  void runsPreLoadBeforeTruncateAndTruncateBeforeLoading() {
    properties.setTruncateBeforeLoad(true);
    properties.setPreLoadSql("classpath:pre.sql");

    engine.migrate("job-1", null, state);

    InOrder order = inOrder(sqlScriptRunner, targetWriter, rowReader);
    order.verify(sqlScriptRunner).runPreLoad("classpath:pre.sql");
    order.verify(targetWriter).truncate(List.of("app_users"));
    order.verify(rowReader).forEachChunk(
      anyString(), anyList(), isNull(), isNull(), anyInt(), any());
  }

  @Test
  void reportsValidatedFlagFromConfigurationWhenThereAreNoPlans() {
    properties.setFailOnEmptyPlan(false);
    when(planner.buildPlans(any())).thenReturn(List.of());
    properties.setValidateAfterLoad(false);

    assertThat(engine.migrate("job-1", null, state).validated()).isFalse();
  }

  @Test
  void runsVacuumEvenWhenValidationIsDisabled() {
    properties.setValidateAfterLoad(false);
    properties.setVacuumAfterLoad(true);

    engine.migrate("job-1", null, state);

    verify(validator, never()).validate(anyList());
    verify(targetWriter).vacuum("app_users");
  }

  @Test
  void failsWithAConfigurationErrorWhenVacuumIsUnsupported() {
    properties.setVacuumAfterLoad(true);
    doThrow(new UnsupportedOperationException("unsupported")).when(targetWriter).vacuum("app_users");

    assertThatThrownBy(() -> engine.migrate("job-1", null, state))
      .isInstanceOf(MigrationConfigurationException.class)
      .hasMessageContaining("vacuum-after-load=true is not supported");
  }

  @Test
  void doesNotRunPostLoadWhenLoadingFails() {
    doThrow(new RuntimeException("boom")).when(rowReader).forEachChunk(
      anyString(), anyList(), any(), any(), anyInt(), any());

    assertThatThrownBy(() -> engine.migrate("job-1", null, state))
      .isInstanceOf(RuntimeException.class)
      .hasMessageContaining("boom");

    verify(sqlScriptRunner, never()).runPostLoad(any());
  }

  @Test
  void runsFailureSqlWhenLoadFailsAfterPreLoad() {
    properties.setPreLoadSql("classpath:pre.sql");
    properties.setFailureSql("classpath:failure.sql");
    doThrow(new RuntimeException("boom")).when(rowReader).forEachChunk(
      anyString(), anyList(), any(), any(), anyInt(), any());

    assertThatThrownBy(() -> engine.migrate("job-1", null, state))
      .isInstanceOf(RuntimeException.class)
      .hasMessageContaining("boom");

    verify(sqlScriptRunner).runFailure("classpath:failure.sql");
  }

  @Test
  void skipsFailureSqlWhenRangeWorkersDidNotStop() {
    properties.setPreLoadSql("classpath:pre.sql");
    properties.setFailureSql("classpath:failure.sql");
    when(rangeTableLoader.isShutdownTimedOut()).thenReturn(true);
    doThrow(new RuntimeException("boom")).when(rowReader).forEachChunk(
      anyString(), anyList(), any(), any(), anyInt(), any());

    assertThatThrownBy(() -> engine.migrate("job-1", null, state))
      .isInstanceOf(RuntimeException.class)
      .hasMessageContaining("boom");

    verify(sqlScriptRunner, never()).runFailure(any());
  }

  @Test
  void doesNotRunFailureSqlWhenTargetStateFailsBeforePreLoad() {
    when(targetWriter.isEmpty("app_users")).thenReturn(false);
    properties.setPreLoadSql("classpath:pre.sql");
    properties.setFailureSql("classpath:failure.sql");

    assertThatThrownBy(() -> engine.migrate("job-1", null, state))
      .isInstanceOf(MigrationConflictException.class);

    verify(sqlScriptRunner, never()).runFailure(any());
  }

  @Test
  void doesNotRunFailureSqlWhenPostLoadCompleted() {
    properties.setPreLoadSql("classpath:pre.sql");
    properties.setPostLoadSql("classpath:post.sql");
    properties.setFailureSql("classpath:failure.sql");
    when(validator.validate(anyList()))
      .thenThrow(new MigrationValidationException("bad", List.of()));

    assertThatThrownBy(() -> engine.migrate("job-1", null, state))
      .isInstanceOf(MigrationValidationException.class);

    verify(sqlScriptRunner).runPostLoad("classpath:post.sql");
    verify(sqlScriptRunner, never()).runFailure(any());
  }

  @Test
  void preservesTheOriginalErrorWhenFailureSqlAlsoFails() {
    properties.setPreLoadSql("classpath:pre.sql");
    properties.setFailureSql("classpath:failure.sql");
    doThrow(new RuntimeException("boom")).when(rowReader).forEachChunk(
      anyString(), anyList(), any(), any(), anyInt(), any());
    doThrow(new RuntimeException("compensation"))
      .when(sqlScriptRunner).runFailure("classpath:failure.sql");

    assertThatThrownBy(() -> engine.migrate("job-1", null, state))
      .isInstanceOf(RuntimeException.class)
      .hasMessageContaining("boom")
      .satisfies(failure -> assertThat(failure.getSuppressed()).hasSize(1));
  }

  @Test
  void keepsTheAdvisoryLockWhenRangeWorkersDidNotStop() {
    when(rangeTableLoader.isShutdownTimedOut()).thenReturn(true);

    engine.migrate("job-1", null, state);

    verify(rangeTableLoader).resetShutdownTimeout();
    verify(advisoryLock, never()).close();
  }

  @Test
  void doesNotRewriteAChunkWhenAnAmbiguousCommitIsAlreadyVisible() {
    TablePlan keyedPlan = new TablePlan(
      "src", "app_users", List.of(new ColumnPlan("ID", "id", "BIGINT")), "ID", "id");
    when(planner.buildPlans(any())).thenReturn(List.of(keyedPlan));
    when(targetWriter.supportsChunkReconciliation()).thenReturn(true);
    when(targetWriter.countKeysBetween("app_users", "id", null, 1L))
      .thenReturn(OptionalLong.of(1L));
    when(targetWriter.write(eq(keyedPlan), anyList())).thenReturn(1L);
    properties.getRetry().setMaxAttempts(2);
    properties.getRetry().setInitialBackoff(java.time.Duration.ofMillis(1));
    properties.getRetry().setMaxBackoff(java.time.Duration.ofMillis(1));

    doAnswer(invocation -> {
      @SuppressWarnings("unchecked")
      Consumer<RowChunk> consumer = invocation.getArgument(5);
      consumer.accept(new RowChunk(List.of(Map.of("ID", 1L)), 1L));

      return null;
    }).when(rowReader).forEachChunk(anyString(), anyList(), anyString(), any(), anyInt(),
      any());

    AtomicInteger transactions = new AtomicInteger();
    when(transactionTemplate.execute(any())).thenAnswer(invocation -> {
      TransactionCallback<?> callback = invocation.getArgument(0);
      Object result = callback.doInTransaction(mock(TransactionStatus.class));

      if (transactions.incrementAndGet() == 1) {
        throw new TransientDataAccessResourceException("commit response lost");
      }

      return result;
    });

    MigrationReport report = engine.migrate("job-1", null, state);

    assertThat(report.rowsLoaded()).isEqualTo(1);
    verify(targetWriter, times(1)).write(eq(keyedPlan), anyList());
    verify(targetWriter, times(1)).countKeysBetween("app_users", "id", null, 1L);
    verify(transactionTemplate, times(1)).execute(any());
  }

  @Test
  void throttlesAuditProgressInASingleStream() {
    when(transactionTemplate.execute(any())).thenReturn(1L);
    doAnswer(invocation -> {
      @SuppressWarnings("unchecked")
      Consumer<RowChunk> consumer = invocation.getArgument(5);

      for (long key = 1; key <= 3; key++) {
        consumer.accept(new RowChunk(List.of(Map.of("ID", key)), key));
      }

      return null;
    }).when(rowReader).forEachChunk(anyString(), anyList(), any(), any(), anyInt(), any());

    engine.migrate("job-1", null, state);

    verify(auditRepository, times(2)).updateProgress(
      anyString(), anyString(), anyInt(), anyInt(), anyLong());
  }

  @Test
  void verifiesTheSourceGuardAgainAfterValidation() {
    engine.migrate("job-1", null, state);

    verify(sourceGuard, times(2)).verify(any());
    verify(auditRepository).recordSourceScn("job-1", null);
  }

  @Test
  void loadsIndependentTablesInParallelBatches() {
    properties.setTableParallelism(2);
    TablePlan secondPlan = new TablePlan(
      "src2", "app_orders", List.of(new ColumnPlan("ID", "id", "BIGINT")), null, null);
    when(planner.buildPlanBatches(any())).thenReturn(List.of(List.of(plan, secondPlan)));
    when(transactionTemplate.execute(any())).thenReturn(1L);
    doAnswer(invocation -> {
      @SuppressWarnings("unchecked")
      Consumer<RowChunk> consumer = invocation.getArgument(5);
      consumer.accept(new RowChunk(List.of(Map.of("ID", 1L)), 1L));

      return null;
    }).when(rowReader).forEachChunk(anyString(), anyList(), any(), any(), anyInt(), any());

    MigrationReport report = engine.migrate("job-1", null, state);

    assertThat(report.tables()).hasSize(2);
    assertThat(report.rowsLoaded()).isEqualTo(2);
    verify(planner).buildPlanBatches(any());
    verify(targetWriter, times(2)).restartSequences(anyString());
  }

  @Test
  void truncatesAndReloadsANonResumableTargetTableWhenEnabled() {
    properties.setResumeEnabled(true);
    properties.setReloadNonResumableTables(true);
    when(targetWriter.isEmpty("app_users")).thenReturn(false);
    when(transactionTemplate.execute(any())).thenReturn(1L);
    doAnswer(invocation -> {
      @SuppressWarnings("unchecked")
      Consumer<RowChunk> consumer = invocation.getArgument(5);
      consumer.accept(new RowChunk(List.of(Map.of("ID", 1L)), 1L));

      return null;
    }).when(rowReader).forEachChunk(anyString(), anyList(), any(), any(), anyInt(), any());

    MigrationReport report = engine.migrate("job-1", null, state);

    verify(targetWriter).truncate(List.of("app_users"));
    assertThat(report.rowsLoaded()).isEqualTo(1);
  }

  @Test
  void rejectsANonResumableTargetTableByDefault() {
    properties.setResumeEnabled(true);
    when(targetWriter.isEmpty("app_users")).thenReturn(false);

    assertThatThrownBy(() -> engine.migrate("job-1", null, state))
      .isInstanceOf(MigrationConflictException.class)
      .hasMessageContaining("reload-non-resumable-tables");
  }

  @Test
  void touchesTheAuditHeartbeatWhileAChunkIsStillRunning() throws Exception {
    properties.getAudit().setHeartbeatInterval(java.time.Duration.ofMillis(5));
    java.util.concurrent.CountDownLatch entered = new java.util.concurrent.CountDownLatch(1);
    java.util.concurrent.CountDownLatch release = new java.util.concurrent.CountDownLatch(1);
    java.util.concurrent.CountDownLatch touched = new java.util.concurrent.CountDownLatch(1);
    doAnswer(invocation -> {
      entered.countDown();
      release.await(5, java.util.concurrent.TimeUnit.SECONDS);

      return null;
    }).when(rowReader).forEachChunk(anyString(), anyList(), any(), any(), anyInt(), any());
    doAnswer(invocation -> {
      touched.countDown();

      return null;
    }).when(auditRepository).touch("job-heart");

    java.util.concurrent.atomic.AtomicReference<Throwable> failure =
      new java.util.concurrent.atomic.AtomicReference<>();
    Thread worker = new Thread(() -> {
      try {
        engine.migrate("job-heart", null, state);
      } catch (Throwable throwable) {
        failure.set(throwable);
      }
    }, "heartbeat-test");
    worker.start();

    try {
      assertThat(entered.await(5, java.util.concurrent.TimeUnit.SECONDS)).isTrue();
      assertThat(touched.await(5, java.util.concurrent.TimeUnit.SECONDS)).isTrue();
    } finally {
      release.countDown();
      worker.join(5_000);
    }

    assertThat(failure.get()).isNull();
  }

  @Test
  void propagatesAFailureFromOneParallelTableWorker() {
    properties.setTableParallelism(2);
    TablePlan secondPlan = new TablePlan(
      "src2", "app_orders", List.of(new ColumnPlan("ID", "id", "BIGINT")), null, null);
    when(planner.buildPlanBatches(any())).thenReturn(List.of(List.of(plan, secondPlan)));
    doAnswer(invocation -> {
      if ("src2".equals(invocation.getArgument(0))) {
        throw new RuntimeException("table boom");
      }

      @SuppressWarnings("unchecked")
      Consumer<RowChunk> consumer = invocation.getArgument(5);
      consumer.accept(new RowChunk(List.of(Map.of("ID", 1L)), 1L));

      return null;
    }).when(rowReader).forEachChunk(anyString(), anyList(), any(), any(), anyInt(), any());
    when(transactionTemplate.execute(any())).thenReturn(1L);

    assertThatThrownBy(() -> engine.migrate("job-1", null, state))
      .isInstanceOf(RuntimeException.class)
      .hasMessageContaining("table boom");
  }

  @Test
  void refusesToSucceedWhenCancelledDuringValidation() {
    MigrationJobState realState = new MigrationJobState("job-cancel", "initial-load", null);
    when(transactionTemplate.execute(any())).thenReturn(1L);
    when(validator.validate(anyList())).thenAnswer(invocation -> {
      realState.requestCancel();

      return List.of();
    });

    assertThatThrownBy(() -> engine.migrate("job-cancel", null, realState))
      .isInstanceOf(MigrationCancelledException.class);

    verify(auditRepository).recordValidation(eq("job-cancel"), anyList());
  }

  @Test
  void failsWhenTheWriterReportsFewerRowsThanTheChunk() {
    doAnswer(invocation -> {
      @SuppressWarnings("unchecked")
      Consumer<RowChunk> consumer = invocation.getArgument(5);
      consumer.accept(new RowChunk(List.of(Map.of("ID", 1), Map.of("ID", 2)), 2L));

      return null;
    }).when(rowReader).forEachChunk(anyString(), anyList(), isNull(), isNull(), anyInt(),
      any());
    when(transactionTemplate.execute(any())).thenReturn(0L);

    assertThatThrownBy(() -> engine.migrate("job-1", null, state))
      .isInstanceOf(MigrationException.class)
      .hasMessageContaining("wrote 0 rows instead of 2");
  }
}
