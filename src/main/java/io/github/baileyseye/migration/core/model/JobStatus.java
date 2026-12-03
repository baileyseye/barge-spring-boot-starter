package io.github.baileyseye.migration.core.model;

/** Lifecycle states of a migration job. */
public enum JobStatus {
  RUNNING,
  SUCCEEDED,
  FAILED,
  CANCELLED
}
