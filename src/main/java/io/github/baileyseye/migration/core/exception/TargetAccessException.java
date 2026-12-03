package io.github.baileyseye.migration.core.exception;

/** Raised when PostgreSQL cannot be written to. */
public class TargetAccessException extends MigrationException {

  public TargetAccessException(String message) {
    super(message);
  }

  public TargetAccessException(String message, Throwable cause) {
    super(message, cause);
  }
}
