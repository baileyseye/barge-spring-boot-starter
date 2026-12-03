package io.github.baileyseye.migration.core.script;

import io.github.baileyseye.migration.core.exception.MigrationException;
import io.github.baileyseye.migration.core.exception.TargetAccessException;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.io.ByteArrayResource;
import org.springframework.core.io.Resource;
import org.springframework.core.io.ResourceLoader;
import org.springframework.core.io.support.EncodedResource;
import org.springframework.jdbc.core.ConnectionCallback;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.init.ScriptUtils;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Executes optional pre-load and post-load SQL scripts against the target database.
 *
 * <p>Scripts are read as UTF-8, a leading byte-order mark is removed, and the whole script runs
 * inside the target transaction. Statements that are not allowed in a transaction, such as
 * {@code VACUUM}, must not be placed here. A post-load script is never executed automatically after
 * a failed load.
 */
public final class SqlScriptRunner {

  private static final Logger log = LoggerFactory.getLogger(SqlScriptRunner.class);

  private final JdbcTemplate targetJdbcTemplate;
  private final TransactionTemplate targetTransactionTemplate;
  private final ResourceLoader resourceLoader;

  public SqlScriptRunner(
    JdbcTemplate targetJdbcTemplate,
    TransactionTemplate targetTransactionTemplate,
    ResourceLoader resourceLoader) {
    this.targetJdbcTemplate = targetJdbcTemplate;
    this.targetTransactionTemplate = targetTransactionTemplate;
    this.resourceLoader = resourceLoader;
  }

  /** Runs the pre-load script; a blank location is skipped. */
  public void runPreLoad(String location) {
    run(location, "pre-load");
  }

  /** Runs the post-load script; a blank location is skipped. */
  public void runPostLoad(String location) {
    run(location, "post-load");
  }

  /** Runs the best-effort compensation script; a blank location is skipped. */
  public void runFailure(String location) {
    run(location, "failure");
  }

  private void run(String location, String phase) {
    if (location == null || location.isBlank()) {
      log.info("{} SQL script is not configured; phase skipped", phase);

      return;
    }

    Resource resource = resourceLoader.getResource(location.trim());

    if (!resource.exists()) {
      throw new MigrationException(
        "SQL script for " + phase + " was not found: " + location);
    }

    log.info("Running {} SQL script: {}", phase, location);

    try {
      String content = resource.getContentAsString(StandardCharsets.UTF_8);

      if (content.startsWith("\uFEFF")) {
        content = content.substring(1);
      }

      EncodedResource encoded = new EncodedResource(
        new ByteArrayResource(content.getBytes(StandardCharsets.UTF_8)), StandardCharsets.UTF_8);

      targetTransactionTemplate.executeWithoutResult(status ->
        targetJdbcTemplate.execute((ConnectionCallback<Void>) connection -> {
          ScriptUtils.executeSqlScript(connection, encoded);

          return null;
        }));
    } catch (IOException exception) {
      throw new TargetAccessException(
        "Unable to read the " + phase + " SQL script: " + location, exception);
    } catch (RuntimeException exception) {
      throw new TargetAccessException(
        "Unable to execute the " + phase + " SQL script: " + location, exception);
    }
  }
}
