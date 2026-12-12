package io.github.baileyseye.migration.core.retry;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.github.baileyseye.migration.config.BargeMigrationProperties;
import java.sql.SQLException;
import java.time.Duration;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.dao.TransientDataAccessResourceException;

class ChunkRetryExecutorTest {

  private final BargeMigrationProperties properties = properties();
  private final ChunkRetryExecutor executor = new ChunkRetryExecutor(properties);

  @Test
  void doesNotRetryConstraintViolations() {
    AtomicInteger attempts = new AtomicInteger();

    assertThatThrownBy(() -> executor.execute("chunk", () -> {
      attempts.incrementAndGet();
      throw new DataIntegrityViolationException("duplicate key");
    })).isInstanceOf(DataIntegrityViolationException.class);

    assertThat(attempts).hasValue(1);
  }

  @Test
  void retriesTransientDataAccessFailures() {
    AtomicInteger attempts = new AtomicInteger();

    executor.execute("chunk", () -> {
      if (attempts.incrementAndGet() < 2) {
        throw new TransientDataAccessResourceException("temporary connection failure");
      }
    });

    assertThat(attempts).hasValue(2);
  }

  @Test
  void retriesTransientSqlStateFromCauseChain() {
    AtomicInteger attempts = new AtomicInteger();

    executor.execute("chunk", () -> {
      if (attempts.incrementAndGet() < 2) {
        throw new IllegalStateException("copy failed", new SQLException("connection lost", "08006"));
      }
    });

    assertThat(attempts).hasValue(2);
  }

  @Test
  void doesNotRetryWhenTheCallerDisablesRetries() {
    AtomicInteger attempts = new AtomicInteger();

    assertThatThrownBy(() -> executor.execute("chunk", 1, () -> {
      attempts.incrementAndGet();
      throw new TransientDataAccessResourceException("temporary connection failure");
    })).isInstanceOf(TransientDataAccessResourceException.class);

    assertThat(attempts).hasValue(1);
  }

  private BargeMigrationProperties properties() {
    BargeMigrationProperties result = new BargeMigrationProperties();
    result.getRetry().setMaxAttempts(3);
    result.getRetry().setInitialBackoff(Duration.ofMillis(1));
    result.getRetry().setMaxBackoff(Duration.ofMillis(1));

    return result;
  }
}
