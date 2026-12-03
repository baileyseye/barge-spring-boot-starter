package io.github.baileyseye.migration.core.model;

import java.util.Map;

/** Aggregate statistics for one table, keyed by target column name. */
public record TableStatistics(
  long rows,
  Map<String, ColumnStatistics> columns) {

  public TableStatistics {
    columns = Map.copyOf(columns);
  }
}
