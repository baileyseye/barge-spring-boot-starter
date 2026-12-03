package io.github.baileyseye.migration.core.exception;

/** Raised when the starter configuration is incomplete or contradictory. */
public class MigrationConfigurationException extends MigrationException {

  public MigrationConfigurationException(String message) {
    super(message);
  }

  public MigrationConfigurationException(String message, Throwable cause) {
    super(message, cause);
  }
}
