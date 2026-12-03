package io.github.baileyseye.migration.core.exception;

import io.github.baileyseye.migration.core.model.ValidationResult;
import java.util.List;

/** Raised when source and target row counts differ and fail-on-validation-mismatch is enabled. */
public class MigrationValidationException extends MigrationException {

  private final transient List<ValidationResult> results;

  public MigrationValidationException(String message, List<ValidationResult> results) {
    super(message);
    this.results = List.copyOf(results);
  }

  public List<ValidationResult> getResults() {
    return results;
  }
}
