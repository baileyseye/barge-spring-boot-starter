package io.github.baileyseye.migration.core.exception;

/** Raised when a job cannot find its audit record. */
public class MigrationJobNotFoundException extends MigrationException {

  public MigrationJobNotFoundException(String jobId) {
    super("Migration job not found: " + jobId);
  }
}
