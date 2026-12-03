package io.eyesyes.migration.core.model;

/** Validation comparison for one table. */
public record ValidationResult(
  String table,
  long sourceRows,
  long targetRows
) {

  public boolean matches() {
    return sourceRows == targetRows;
  }
}
