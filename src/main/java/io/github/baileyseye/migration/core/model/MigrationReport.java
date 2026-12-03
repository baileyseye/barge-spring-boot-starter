package io.github.baileyseye.migration.core.model;

import java.time.Instant;
import java.util.List;

/**
 * Result of a complete migration run.
 *
 * @since 0.1.0
 */
public record MigrationReport(
  String jobId,
  String mode,
  String status,
  Instant startedAt,
  Instant finishedAt,
  long rowsLoaded,
  boolean validated,
  List<TableReport> tables,
  String error) {

  public MigrationReport {
    tables = List.copyOf(tables);
  }
}
