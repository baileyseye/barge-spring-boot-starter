package io.github.baileyseye.migration.metrics;

import io.github.baileyseye.migration.core.model.MigrationReport;

/** Optional metrics sink. The default implementation is a no-op. */
public interface MigrationMetrics {

  void success(MigrationReport report);

  void failure();

  void cancelled();

  static MigrationMetrics noop() {
    return Noop.INSTANCE;
  }

  /** No-op implementation used when micrometer is absent. */
  final class Noop implements MigrationMetrics {

    private static final Noop INSTANCE = new Noop();

    private Noop() {
    }

    @Override
    public void success(MigrationReport report) {
      // No metrics backend.
    }

    @Override
    public void failure() {
      // No metrics backend.
    }

    @Override
    public void cancelled() {
      // No metrics backend.
    }
  }
}
