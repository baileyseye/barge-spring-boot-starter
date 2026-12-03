package io.github.baileyseye.migration.config;

import io.github.baileyseye.migration.core.exception.MigrationConfigurationException;
import org.springframework.boot.diagnostics.AbstractFailureAnalyzer;
import org.springframework.boot.diagnostics.FailureAnalysis;

/** Human-readable startup failure for invalid Barge migration configuration. */
public class BargeMigrationFailureAnalyzer
  extends AbstractFailureAnalyzer<MigrationConfigurationException> {

  @Override
  protected FailureAnalysis analyze(Throwable rootFailure, MigrationConfigurationException cause) {
    return new FailureAnalysis(
      "Barge migration configuration is invalid: " + cause.getMessage(),
      "Fix the barge.migration.* properties, or disable the starter with "
        + "barge.migration.enabled=false.",
      cause);
  }
}
