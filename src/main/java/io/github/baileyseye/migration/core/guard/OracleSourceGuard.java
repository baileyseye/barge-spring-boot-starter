package io.github.baileyseye.migration.core.guard;

import io.github.baileyseye.migration.config.BargeMigrationProperties;
import io.github.baileyseye.migration.core.exception.MigrationConfigurationException;
import io.github.baileyseye.migration.core.exception.MigrationConflictException;
import java.util.Locale;
import java.util.concurrent.atomic.AtomicBoolean;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;

/**
 * Verifies that an Oracle source schema is idle and captures its SCN around an initial load.
 *
 * <p>SCN capture first calls {@code DBMS_FLASHBACK.GET_SYSTEM_CHANGE_NUMBER} and falls back to
 * {@code V$DATABASE.CURRENT_SCN}. When both fail, {@code source-guard.require-scn=false} logs a
 * warning and continues without an SCN, while {@code require-scn=true} aborts the job. The fallback
 * only affects SCN capture and never weakens the active-session check.
 *
 * <p>This is intentionally an Oracle-specific guard: the starter still owns the Oracle source
 * adapter. If the account cannot read {@code V$SESSION}/{@code V$DATABASE}, either grant the
 * required privileges or disable the guard.
 */
public class OracleSourceGuard {

  private static final Logger log = LoggerFactory.getLogger(OracleSourceGuard.class);

  private final JdbcTemplate jdbcTemplate;
  private final BargeMigrationProperties properties;
  private final AtomicBoolean scopeWarningLogged = new AtomicBoolean();

  public OracleSourceGuard(JdbcTemplate jdbcTemplate, BargeMigrationProperties properties) {
    this.jdbcTemplate = jdbcTemplate;
    this.properties = properties;
  }

  public Snapshot capture() {
    BargeMigrationProperties.SourceGuard guard = properties.getSourceGuard();

    if (!guard.isEnabled()) {
      return new Snapshot(-1, null);
    }

    if (guard.isRequireIdle() && !guard.isFailOnScnChange()
      && scopeWarningLogged.compareAndSet(false, true)) {
      log.warn("source-guard.require-idle checks only active sessions in schema {}; writes from "
        + "other schemas are not detected and SCN changes are not fatal because "
        + "source-guard.fail-on-scn-change=false", schema());
    }

    long activeSessions = guard.isRequireIdle() ? activeSessions() : -1;

    if (guard.isRequireIdle() && activeSessions > 0) {
      throw new MigrationConflictException("Oracle source schema '" + schema() + "' has "
        + activeSessions + " active user session(s). Stop all source writes before initial-load "
        + "or disable barge.migration.source-guard.require-idle.");
    }

    Long scn = guard.isCaptureScn() ? currentScn() : null;
    log.info("Oracle source guard: schema={}, activeSessions={}, scn={}",
      schema(), activeSessions, scn);

    return new Snapshot(activeSessions, scn);
  }

  public void verify(Snapshot snapshot) {
    BargeMigrationProperties.SourceGuard guard = properties.getSourceGuard();

    if (!guard.isEnabled()) {
      return;
    }

    if (guard.isRequireIdle()) {
      long activeSessions = activeSessions();

      if (activeSessions > 0) {
        throw new MigrationConflictException("Oracle source schema '" + schema() + "' has "
          + activeSessions + " active user session(s) after the load. The source was not idle "
          + "during migration.");
      }
    }

    if (guard.isCaptureScn()) {
      Long scn = currentScn();

      if (snapshot.scn() != null && scn != null && !snapshot.scn().equals(scn)) {
        String message = "Oracle source SCN changed during migration: " + snapshot.scn()
          + " -> " + scn + ". Verify that no source writes occurred.";

        if (guard.isFailOnScnChange()) {
          throw new MigrationConflictException(message);
        }

        log.info(message);
      }

      log.info("Oracle source guard completed: scn={}", scn);
    }
  }

  private long activeSessions() {
    String sql = "SELECT COUNT(*) FROM V$SESSION"
      + " WHERE TYPE = 'USER'"
      + " AND STATUS = 'ACTIVE'"
      + " AND SCHEMANAME = ?"
      + " AND SID <> SYS_CONTEXT('USERENV', 'SID')";

    try {
      Long count = jdbcTemplate.queryForObject(sql, Long.class, schema());

      return count == null ? 0 : count;
    } catch (RuntimeException exception) {
      throw new MigrationConfigurationException(
        "Unable to check active Oracle sessions. Grant SELECT ON V_$SESSION to '"
          + properties.getSource().getUsername() + "' or disable "
          + "barge.migration.source-guard.require-idle.", exception);
    }
  }

  private Long currentScn() {
    try {
      return jdbcTemplate.queryForObject(
        "SELECT DBMS_FLASHBACK.GET_SYSTEM_CHANGE_NUMBER FROM dual", Long.class);
    } catch (RuntimeException exception) {
      log.debug("DBMS_FLASHBACK.GET_SYSTEM_CHANGE_NUMBER is unavailable: {}",
        exception.getMessage());
    }

    try {
      return jdbcTemplate.queryForObject("SELECT CURRENT_SCN FROM V$DATABASE", Long.class);
    } catch (RuntimeException exception) {
      if (properties.getSourceGuard().isRequireScn()) {
        throw new MigrationConfigurationException(
          "Unable to read Oracle CURRENT_SCN. Grant SELECT ON V_$DATABASE or EXECUTE ON "
            + "DBMS_FLASHBACK to '" + properties.getSource().getUsername()
            + "', or set barge.migration.source-guard.require-scn=false.", exception);
      }

      log.warn("Unable to read the Oracle SCN; continuing because "
        + "barge.migration.source-guard.require-scn=false: {}", exception.getMessage());

      return null;
    }
  }

  private String schema() {
    String configured = properties.getSource().getSchema();

    if (configured == null || configured.isBlank()) {
      configured = properties.getSource().getUsername();
    }

    return configured == null ? "" : configured.trim().toUpperCase(Locale.ROOT);
  }

  /** Source state captured before the load. */
  public record Snapshot(long activeSessions, Long scn) {
  }
}
