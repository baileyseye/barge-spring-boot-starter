package io.github.baileyseye.migration.core.model;

import java.util.List;

/**
 * Resolved migration plan for one table.
 *
 * <p>A numeric single-column primary key enables keyset pagination and resume. All other tables are
 * streamed as a single ordered scan.
 */
public record TablePlan(
  String sourceTable,
  String targetTable,
  List<ColumnPlan> columns,
  String sourceKeyColumn,
  String targetKeyColumn,
  List<ColumnPlan> validationOnlyColumns) {

  public TablePlan {
    columns = List.copyOf(columns);
    validationOnlyColumns = List.copyOf(validationOnlyColumns);
  }

  public TablePlan(
    String sourceTable,
    String targetTable,
    List<ColumnPlan> columns,
    String sourceKeyColumn,
    String targetKeyColumn) {
    this(sourceTable, targetTable, columns, sourceKeyColumn, targetKeyColumn, List.of());
  }

  public boolean keyset() {
    return sourceKeyColumn != null && targetKeyColumn != null;
  }

  public List<String> sourceColumns() {
    return columns.stream().map(ColumnPlan::sourceColumn).toList();
  }

  public List<String> targetColumns() {
    return columns.stream().map(ColumnPlan::targetColumn).toList();
  }

  /** All columns checked after load: written columns plus read-only generated target columns. */
  public List<ColumnPlan> validationColumns() {
    return java.util.stream.Stream.concat(columns.stream(), validationOnlyColumns.stream()).toList();
  }
}
