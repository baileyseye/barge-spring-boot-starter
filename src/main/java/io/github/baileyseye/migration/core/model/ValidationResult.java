package io.github.baileyseye.migration.core.model;

import java.util.List;

/** Validation comparison for one table. */
public record ValidationResult(
  String table,
  long sourceRows,
  long targetRows,
  List<String> differences) {

  public ValidationResult {
    differences = List.copyOf(differences);
  }

  public boolean matches() {
    return sourceRows == targetRows && differences.isEmpty();
  }
}
