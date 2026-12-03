package io.github.baileyseye.migration.core.model;

/** One source-to-target column pair. */
public record ColumnPlan(String sourceColumn, String targetColumn, String targetTypeName) {
}
