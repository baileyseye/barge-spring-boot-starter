package io.github.baileyseye.migration.core.exception;

/** Raised when the Oracle source cannot be read. */
public class SourceAccessException extends MigrationException {

  public SourceAccessException(String message, Throwable cause) {
    super(message, cause);
  }
}
