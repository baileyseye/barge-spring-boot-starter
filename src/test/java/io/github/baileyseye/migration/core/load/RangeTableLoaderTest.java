package io.github.baileyseye.migration.core.load;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.nullable;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import io.github.baileyseye.migration.config.BargeMigrationProperties;
import io.github.baileyseye.migration.core.exception.MigrationCancelledException;
import io.github.baileyseye.migration.core.exception.MigrationException;
import io.github.baileyseye.migration.core.model.ColumnPlan;
import io.github.baileyseye.migration.core.model.TablePlan;
import io.github.baileyseye.migration.core.reader.RangeRowReader;
import io.github.baileyseye.migration.core.retry.ChunkRetryExecutor;
import io.github.baileyseye.migration.core.writer.TargetWriter;
import io.github.baileyseye.migration.job.MigrationAuditRepository;
import io.github.baileyseye.migration.job.MigrationJobState;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.OptionalLong;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.springframework.dao.TransientDataAccessResourceException;
import org.springframework.transaction.support.TransactionTemplate;

class RangeTableLoaderTest {

  private final RangeRowReader reader = mock(RangeRowReader.class);
  private final TargetWriter writer = mock(TargetWriter.class);
  private final MigrationAuditRepository auditRepository = mock(MigrationAuditRepository.class);
  private final MigrationJobState state = mock(MigrationJobState.class);
  private final TransactionTemplate transactionTemplate = mock(TransactionTemplate.class);
  private final BargeMigrationProperties properties = new BargeMigrationProperties();
  private final RangeTableLoader loader = new RangeTableLoader(properties);

  private final TablePlan plan = new TablePlan(
    "src", "t", List.of(new ColumnPlan("ID", "id", "BIGINT")), "ID", "id");

  RangeTableLoaderTest() {
    doAnswer(invocation -> {
      @SuppressWarnings("unchecked")
      java.util.function.Consumer<Object> consumer = invocation.getArgument(0);
      consumer.accept(null);

      return null;
    }).when(transactionTemplate).executeWithoutResult(any());
    when(state.getTablesTotal()).thenReturn(1);
    when(state.getTablesCompleted()).thenReturn(0);
  }

  @Test
  void loadsAllRangesAndResumesEachRangeFromTarget() {
    properties.setRangeParallelism(3);
    properties.setChunkSize(2);
    properties.setResumeEnabled(true);
    when(reader.minKey("src", "ID")).thenReturn(OptionalLong.of(1L));
    when(reader.maxKey("src", "ID")).thenReturn(OptionalLong.of(9L));
    when(writer.maxKeyBetween(eq("t"), eq("id"), anyLong(), anyLong()))
      .thenReturn(OptionalLong.empty());
    when(reader.readPage(anyString(), anyList(), anyString(), nullable(Long.class), anyLong(), anyInt()))
      .thenAnswer(invocation -> page(invocation.getArgument(3), invocation.getArgument(4),
        invocation.getArgument(5)));
    when(writer.write(eq(plan), anyList()))
      .thenAnswer(invocation -> (long) ((List<?>) invocation.getArgument(1)).size());

    long loaded = loader.load("job", plan, 0, reader, writer, retryExecutor(),
      transactionTemplate, state, auditRepository, null);

    assertThat(loaded).isEqualTo(9);
    verify(writer, times(3)).maxKeyBetween(eq("t"), eq("id"), anyLong(), anyLong());
    verify(writer, times(6)).write(eq(plan), anyList());
  }

  @Test
  void stopsWritingAfterCancellation() {
    properties.setRangeParallelism(1);
    properties.setChunkSize(2);
    when(reader.minKey("src", "ID")).thenReturn(OptionalLong.of(1L));
    when(reader.maxKey("src", "ID")).thenReturn(OptionalLong.of(5L));
    when(reader.readPage(anyString(), anyList(), anyString(), nullable(Long.class), anyLong(), anyInt()))
      .thenAnswer(invocation -> page(invocation.getArgument(3), invocation.getArgument(4),
        invocation.getArgument(5)));
    when(writer.write(eq(plan), anyList()))
      .thenAnswer(invocation -> (long) ((List<?>) invocation.getArgument(1)).size());

    AtomicInteger checks = new AtomicInteger();
    doAnswer(invocation -> {
      if (checks.incrementAndGet() > 1) {
        throw new MigrationCancelledException("cancelled");
      }

      return null;
    }).when(state).checkCancelled();

    assertThatThrownBy(() -> loader.load("job", plan, 0, reader, writer, retryExecutor(),
      transactionTemplate, state, auditRepository, null))
      .isInstanceOf(MigrationCancelledException.class);

    verify(writer, times(1)).write(eq(plan), anyList());
  }

  @Test
  void capsRangeWorkersByTheSourceRowCount() {
    properties.setRangeParallelism(8);
    when(reader.minKey("src", "ID")).thenReturn(OptionalLong.of(1L));
    when(reader.maxKey("src", "ID")).thenReturn(OptionalLong.of(100L));
    when(reader.countRows("src", "ID", 1L, 100L)).thenReturn(OptionalLong.of(2L));
    when(reader.readPage(anyString(), anyList(), anyString(), nullable(Long.class), anyLong(), anyInt()))
      .thenReturn(List.of());

    long loaded = loader.load("job", plan, 0, reader, writer, retryExecutor(),
      transactionTemplate, state, auditRepository, null);

    assertThat(loaded).isZero();
    verify(reader, times(2)).readPage(anyString(), anyList(), anyString(),
      nullable(Long.class), anyLong(), anyInt());
  }

  @Test
  void loadsTheMinimumLongKeyWithoutSkippingIt() {
    properties.setRangeParallelism(1);
    properties.setChunkSize(1);
    properties.setResumeEnabled(false);
    when(reader.minKey("src", "ID")).thenReturn(OptionalLong.of(Long.MIN_VALUE));
    when(reader.maxKey("src", "ID")).thenReturn(OptionalLong.of(Long.MIN_VALUE));

    List<Long> lowerBounds = new ArrayList<>();
    doAnswer(invocation -> {
      Long after = invocation.getArgument(3);
      lowerBounds.add(after);

      return after == null ? List.of(Map.of("ID", Long.MIN_VALUE)) : List.of();
    }).when(reader).readPage(anyString(), anyList(), anyString(), nullable(Long.class),
      anyLong(), anyInt());
    when(writer.write(eq(plan), anyList()))
      .thenAnswer(invocation -> (long) ((List<?>) invocation.getArgument(1)).size());

    long loaded = loader.load("job", plan, 0, reader, writer, retryExecutor(),
      transactionTemplate, state, auditRepository, null);

    assertThat(loaded).isEqualTo(1);
    assertThat(lowerBounds).containsExactly(null, Long.MIN_VALUE);
  }

  @Test
  void skipsAWriteThatWasCommittedBeforeAnAmbiguousRetry() {
    properties.setRangeParallelism(1);
    properties.setChunkSize(1);
    properties.setResumeEnabled(false);
    properties.getRetry().setMaxAttempts(2);
    properties.getRetry().setInitialBackoff(java.time.Duration.ofMillis(1));
    properties.getRetry().setMaxBackoff(java.time.Duration.ofMillis(1));
    when(reader.minKey("src", "ID")).thenReturn(OptionalLong.of(1L));
    when(reader.maxKey("src", "ID")).thenReturn(OptionalLong.of(1L));
    when(reader.readPage(anyString(), anyList(), anyString(), nullable(Long.class), anyLong(),
      anyInt())).thenAnswer(invocation -> {
        Long after = invocation.getArgument(3);

        return after == null || after == 0L ? List.of(Map.of("ID", 1L)) : List.of();
      });
    when(writer.supportsChunkReconciliation()).thenReturn(true);
    when(writer.countKeysBetween("t", "id", 0L, 1L)).thenReturn(OptionalLong.of(1L));
    when(writer.write(eq(plan), anyList()))
      .thenThrow(new TransientDataAccessResourceException("commit response lost"));

    long loaded = loader.load("job", plan, 0, reader, writer, retryExecutor(),
      transactionTemplate, state, auditRepository, null);

    assertThat(loaded).isEqualTo(1);
    verify(writer, times(1)).write(eq(plan), anyList());
    verify(writer, times(1)).countKeysBetween("t", "id", 0L, 1L);
  }

  @Test
  void propagatesAFailureFromOneRangeAndStopsOtherWrites() throws Exception {
    properties.setRangeParallelism(2);
    properties.setChunkSize(1);
    properties.setShutdownTimeoutSeconds(5);
    when(reader.minKey("src", "ID")).thenReturn(OptionalLong.of(1L));
    when(reader.maxKey("src", "ID")).thenReturn(OptionalLong.of(2L));
    when(reader.readPage(anyString(), anyList(), anyString(), nullable(Long.class), anyLong(), anyInt()))
      .thenAnswer(invocation -> {
        long to = invocation.getArgument(4);

        if (to == 2L) {
          throw new IllegalStateException("boom");
        }

        return List.of(Map.of("ID", 1L));
      });

    AtomicInteger writes = new AtomicInteger();
    when(writer.write(eq(plan), anyList())).thenAnswer(invocation -> {
      writes.incrementAndGet();

      return (long) ((List<?>) invocation.getArgument(1)).size();
    });

    assertThatThrownBy(() -> loader.load("job", plan, 0, reader, writer, retryExecutor(),
      transactionTemplate, state, auditRepository, null))
      .isInstanceOf(IllegalStateException.class)
      .hasMessageContaining("boom");

    int writesAtReturn = writes.get();
    Thread.sleep(150);

    assertThat(writes.get()).isEqualTo(writesAtReturn);
  }

  @Test
  void slowButFiniteLoadIsNotLimitedByTheShutdownTimeout() throws Exception {
    properties.setRangeParallelism(1);
    properties.setChunkSize(1);
    properties.setShutdownTimeoutSeconds(1);
    properties.setRangeLoadTimeoutSeconds(0);
    when(reader.minKey("src", "ID")).thenReturn(OptionalLong.of(1L));
    when(reader.maxKey("src", "ID")).thenReturn(OptionalLong.of(1L));
    when(reader.readPage(anyString(), anyList(), anyString(), nullable(Long.class), anyLong(), anyInt()))
      .thenAnswer(invocation -> {
        long after = invocation.getArgument(3);
        long to = invocation.getArgument(4);

        if (after >= to) {
          return List.of();
        }

        Thread.sleep(1_500);

        return List.of(Map.of("ID", after + 1));
      });
    when(writer.write(eq(plan), anyList()))
      .thenAnswer(invocation -> (long) ((List<?>) invocation.getArgument(1)).size());

    long loaded = loader.load("job", plan, 0, reader, writer, retryExecutor(),
      transactionTemplate, state, auditRepository, null);

    assertThat(loaded).isEqualTo(1);
  }

  @Test
  void failsWhenARangeWorkerNeverFinishes() throws Exception {
    properties.setRangeParallelism(1);
    properties.setChunkSize(1);
    properties.setShutdownTimeoutSeconds(1);
    properties.setRangeLoadTimeoutSeconds(1);
    when(reader.minKey("src", "ID")).thenReturn(OptionalLong.of(1L));
    when(reader.maxKey("src", "ID")).thenReturn(OptionalLong.of(1L));
    CountDownLatch release = new CountDownLatch(1);
    when(reader.readPage(anyString(), anyList(), anyString(), nullable(Long.class), anyLong(), anyInt()))
      .thenAnswer(invocation -> {
        awaitUninterruptibly(release, 10);

        return List.of(Map.of("ID", 1L));
      });
    when(writer.write(eq(plan), anyList()))
      .thenAnswer(invocation -> (long) ((List<?>) invocation.getArgument(1)).size());

    long started = System.nanoTime();
    assertThatThrownBy(() -> loader.load("job", plan, 0, reader, writer, retryExecutor(),
      transactionTemplate, state, auditRepository, null))
      .isInstanceOf(MigrationException.class)
      .hasMessageContaining("timed out");

    assertThat(TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started)).isLessThan(5_000);
    assertThat(loader.isShutdownTimedOut()).isTrue();

    release.countDown();
  }

  @Test
  void waitsForRangeWorkersWhenTheLoaderIsInterrupted() throws Exception {
    properties.setRangeParallelism(1);
    properties.setChunkSize(1);
    properties.setShutdownTimeoutSeconds(5);
    when(reader.minKey("src", "ID")).thenReturn(OptionalLong.of(1L));
    when(reader.maxKey("src", "ID")).thenReturn(OptionalLong.of(2L));
    when(reader.readPage(anyString(), anyList(), anyString(), nullable(Long.class), anyLong(), anyInt()))
      .thenAnswer(invocation -> {
        long after = invocation.getArgument(3);
        long to = invocation.getArgument(4);

        if (after >= to) {
          return List.of();
        }

        return List.of(Map.of("ID", after + 1));
      });

    CountDownLatch writeStarted = new CountDownLatch(1);
    CountDownLatch releaseWrite = new CountDownLatch(1);
    when(writer.write(eq(plan), anyList())).thenAnswer(invocation -> {
      writeStarted.countDown();
      awaitUninterruptibly(releaseWrite, 5);

      return (long) ((List<?>) invocation.getArgument(1)).size();
    });

    java.util.concurrent.atomic.AtomicReference<Throwable> failure =
      new java.util.concurrent.atomic.AtomicReference<>();
    Thread loadThread = new Thread(() -> {
      try {
        loader.load("job", plan, 0, reader, writer, retryExecutor(), transactionTemplate,
          state, auditRepository, null);
      } catch (Throwable throwable) {
        failure.set(throwable);
      }
    });

    loadThread.start();

    assertThat(writeStarted.await(2, TimeUnit.SECONDS)).isTrue();
    loadThread.interrupt();
    Thread.sleep(200);
    assertThat(loadThread.isAlive())
      .as("load must wait for the blocked range worker before returning")
      .isTrue();

    releaseWrite.countDown();
    loadThread.join(5_000);

    assertThat(loadThread.isAlive()).isFalse();
    assertThat(failure.get()).isInstanceOf(MigrationException.class);
  }

  private void awaitUninterruptibly(CountDownLatch latch, long timeoutSeconds) {
    long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(timeoutSeconds);

    while (System.nanoTime() < deadline) {
      try {
        if (latch.await(50, TimeUnit.MILLISECONDS)) {
          return;
        }
      } catch (InterruptedException exception) {
        Thread.interrupted();
      }
    }
  }

  private ChunkRetryExecutor retryExecutor() {
    return new ChunkRetryExecutor(properties);
  }

  private List<Map<String, Object>> page(Long after, long to, int limit) {
    long start = after == null ? Long.MIN_VALUE : after + 1;

    if (start > to) {
      return List.of();
    }

    List<Map<String, Object>> rows = new ArrayList<>();

    for (long key = start; key <= to && rows.size() < limit; key++) {
      rows.add(Map.of("ID", key));
    }

    return rows;
  }
}
