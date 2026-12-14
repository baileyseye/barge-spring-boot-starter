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
  boolean autoIncrement,
  boolean generated) {

  public ColumnMetadata(
    String name,
    String typeName,
    int jdbcType,
    int size,
    int decimalDigits,
    boolean nullable,
    String defaultValue,
    boolean autoIncrement) {
    this(name, typeName, jdbcType, size, decimalDigits, nullable, defaultValue, autoIncrement, false);
  }

  public boolean hasDefault() {
    return defaultValue != null && !defaultValue.isBlank();
  }
}
