package io.eyesyes.migration.core.retry;

import io.eyesyes.migration.config.EyesYesMigrationProperties;
import io.eyesyes.migration.core.exception.MigrationCancelledException;
import io.eyesyes.migration.core.exception.MigrationException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** Retries one chunk with exponential backoff. */
public class ChunkRetryExecutor {

  private static final Logger log = LoggerFactory.getLogger(ChunkRetryExecutor.class);

  private final EyesYesMigrationProperties properties;

  public ChunkRetryExecutor(EyesYesMigrationProperties properties) {
    this.properties = properties;
  }

  public void execute(String description, Runnable action) {
    int maxAttempts = Math.max(properties.getRetry().getMaxAttempts(), 1);
    long backoff = Math.max(properties.getRetry().getInitialBackoff().toMillis(), 0);
    long maxBackoff = Math.max(properties.getRetry().getMaxBackoff().toMillis(), backoff);
    RuntimeException lastFailure = null;

    for (int attempt = 1; attempt <= maxAttempts; attempt++) {
      try {
        action.run();
        return;
      } catch (MigrationCancelledException exception) {
        throw exception;
      } catch (RuntimeException exception) {
        lastFailure = exception;

        if (attempt == maxAttempts) {
          break;
        }

        log.warn("{} failed on attempt {}/{}, retrying: {}", description, attempt, maxAttempts,
          exception.getMessage());

        try {
          Thread.sleep(backoff);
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
}
