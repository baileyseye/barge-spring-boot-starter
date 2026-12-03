package io.github.baileyseye.migration.core.exception;

/** Raised between chunks when a job cancellation was requested. */
public class MigrationCancelledException extends MigrationException {

  public MigrationCancelledException(String message) {
    super(message);
  }
}
