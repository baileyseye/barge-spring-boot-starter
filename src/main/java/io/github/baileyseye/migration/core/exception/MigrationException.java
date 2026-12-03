package io.github.baileyseye.migration.core.exception;

/** Base exception for all migration failures. */
public class MigrationException extends RuntimeException {

  public MigrationException(String message) {
    super(message);
  }

  public MigrationException(String message, Throwable cause) {
    super(message, cause);
  }
}
