package io.github.baileyseye.migration.core.model;

/** JDBC column metadata shared by Oracle and PostgreSQL readers. */
public record ColumnMetadata(
  String name,
  String typeName,
  int jdbcType,
  int size,
  int decimalDigits,
  boolean nullable,
  String defaultValue,
  boolean autoIncrement) {

  public boolean hasDefault() {
    return defaultValue != null && !defaultValue.isBlank();
  }
}
