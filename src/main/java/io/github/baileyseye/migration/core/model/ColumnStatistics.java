package io.github.baileyseye.migration.core.model;

import java.math.BigDecimal;

/**
 * Aggregate statistics for one column, used to compare the source and target after a load.
 *
 * <p>Only the metrics relevant to the column type are populated. For example, {@code numericSum} is
 * set for exact numeric columns, {@code totalLength} for text/binary columns and {@code trueCount}
 * for boolean columns.
 */
public record ColumnStatistics(
  long nonNull,
  Long distinctCount,
  BigDecimal numericSum,
  String min,
  String max,
  Long totalLength,
  Long trueCount) {
}
