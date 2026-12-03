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
  String targetKeyColumn) {

  public TablePlan {
    columns = List.copyOf(columns);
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
}
