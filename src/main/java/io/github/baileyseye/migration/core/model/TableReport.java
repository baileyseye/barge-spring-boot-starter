package io.github.baileyseye.migration.core.model;

/** Outcome of migrating one table. */
public record TableReport(
  String table,
  long rowsLoaded,
  long durationMillis,
  String status,
  String error) {

  public static TableReport succeeded(String table, long rows, long duration) {
    return new TableReport(table, rows, duration, "SUCCEEDED", null);
  }

  public static TableReport failed(String table, long rows, long duration, String error) {
    return new TableReport(table, rows, duration, "FAILED", error);
  }
}
