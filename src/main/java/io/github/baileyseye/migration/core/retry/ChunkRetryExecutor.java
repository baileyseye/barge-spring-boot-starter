package io.github.baileyseye.migration.core.retry;

import io.github.baileyseye.migration.config.BargeMigrationProperties;
import io.github.baileyseye.migration.core.exception.MigrationCancelledException;
import io.github.baileyseye.migration.core.exception.MigrationException;
import java.net.ConnectException;
import java.net.SocketTimeoutException;
import java.sql.SQLException;
import java.sql.SQLRecoverableException;
import java.sql.SQLTransientException;
import java.util.concurrent.ThreadLocalRandom;
import java.util.function.Supplier;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.TransientDataAccessException;

/** Retries one chunk with exponential backoff and up to 25% jitter. */
public class ChunkRetryExecutor {

  private static final Logger log = LoggerFactory.getLogger(ChunkRetryExecutor.class);

  private final BargeMigrationProperties properties;

  public ChunkRetryExecutor(BargeMigrationProperties properties) {
    this.properties = properties;
  }

  public void execute(String description, Runnable action) {
    execute(description, properties.getRetry().getMaxAttempts(), () -> {
      action.run();

      return null;
    });
  }

  /** Executes an action with the configured retry policy. */
  public <T> T execute(String description, Supplier<T> action) {
    return execute(description, properties.getRetry().getMaxAttempts(), action);
  }

  /**
   * Executes an action with an explicit attempt limit. Callers use {@code 1} when a repeated write
   * would not be idempotent and the target cannot reconcile an ambiguous commit.
   *
   * @since 0.4.0
   */
  public <T> T execute(String description, int attempts, Supplier<T> action) {
    int maxAttempts = Math.max(attempts, 1);
    long backoff = Math.max(properties.getRetry().getInitialBackoff().toMillis(), 0);
    long maxBackoff = Math.max(properties.getRetry().getMaxBackoff().toMillis(), backoff);
    RuntimeException lastFailure = null;

    for (int attempt = 1; attempt <= maxAttempts; attempt++) {
      try {
        return action.get();
      } catch (MigrationCancelledException exception) {
        throw exception;
      } catch (RuntimeException exception) {
        if (!isTransient(exception)) {
          log.warn("{} failed with a non-transient error, not retrying: {}",
            description, exception.getMessage());
          throw exception;
        }

        lastFailure = exception;

        if (attempt == maxAttempts) {
          break;
        }

        log.warn("{} failed on attempt {}/{}, retrying: {}", description, attempt, maxAttempts,
          exception.getMessage());

        try {
          Thread.sleep(backoff + jitter(backoff));
        } catch (InterruptedException interrupted) {
          Thread.currentThread().interrupt();
          throw new MigrationException("Interrupted while retrying " + description, interrupted);
        }

        backoff = Math.min(backoff == 0 ? 1 : backoff * 2, maxBackoff);
      }
    }

    throw lastFailure == null
      ? new MigrationException(description + " failed")
      : lastFailure;
  }

  private long jitter(long backoff) {
    return backoff <= 0 ? 0 : ThreadLocalRandom.current().nextLong(backoff / 4 + 1);
  }

  /**
   * Only connection/transaction/serialization failures are retried. A constraint violation or a
   * bad SQL statement will fail on every attempt, so retrying it only delays the real error.
   */
  private boolean isTransient(Throwable failure) {
    for (Throwable current = failure; current != null; current = current.getCause()) {
      if (current instanceof TransientDataAccessException
        || current instanceof SQLTransientException
        || current instanceof SQLRecoverableException
        || current instanceof ConnectException
        || current instanceof SocketTimeoutException) {
        return true;
      }

      if (current instanceof SQLException sqlException) {
        String sqlState = sqlException.getSQLState();

        if (sqlState != null && (sqlState.startsWith("08")
          || sqlState.startsWith("40")
          || sqlState.startsWith("53"))) {
          return true;
        }
      }
    }

    return false;
  }
}
