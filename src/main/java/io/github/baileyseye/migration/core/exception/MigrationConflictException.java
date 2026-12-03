package io.github.baileyseye.migration.core.exception;

/** Raised when a migration is already running or a target table is in an unsafe state. */
public class MigrationConflictException extends MigrationException {

  public MigrationConflictException(String message) {
    super(message);
  }

  public MigrationConflictException(String message, Throwable cause) {
    super(message, cause);
  }
}
