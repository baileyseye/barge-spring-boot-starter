package io.github.baileyseye.migration.config;

import io.github.baileyseye.migration.core.exception.MigrationConfigurationException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.beans.factory.InitializingBean;
import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * Configuration for the Barge Oracle to PostgreSQL migration starter.
 *
 * <p>Only {@code barge.migration.source.url}, {@code source.username} and {@code source.password}
 * are mandatory. Everything else has a safe default.
 *
 * @since 0.1.0
 */
@ConfigurationProperties(prefix = "barge.migration")
public class BargeMigrationProperties implements InitializingBean {

  /** Master switch for the starter. When false no migration infrastructure is created. */
  private boolean enabled = true;

  /** Number of rows read from Oracle and written to PostgreSQL per chunk. */
  private int chunkSize = 5_000;

  /**
   * Maximum estimated size of one materialized parallel range page in bytes. {@code 0} disables
   * the limit. This guards {@code range-parallelism > 1} against out-of-memory errors when a chunk
   * contains large LOB values.
   *
   * @since 0.4.0
   */
  private long maxLobPageBytes = 64L * 1024 * 1024;

  /** Number of worker threads used for asynchronous jobs. */
  private int parallelism = 1;

  /**
   * Number of tables at the same foreign-key dependency level loaded concurrently. Values above 1
   * require enough source and target pool connections for all workers. Default: 1 (sequential).
   */
  private int tableParallelism = 1;

  /**
   * How long shutdown waits for an in-flight async job or for range-worker cleanup after a failure,
   * in seconds.
   */
  private int shutdownTimeoutSeconds = 30;

  /**
   * Maximum time, in seconds, to wait for the normal completion of all ranges of one table.
   * {@code 0} (default) means no limit, so a slow but progressing load is never interrupted by a
   * duration budget. This is independent of {@code shutdown-timeout-seconds}, which only bounds the
   * wait after a failure or cancellation.
   */
  private int rangeLoadTimeoutSeconds = 0;

  /** JDBC fetch size used when streaming rows from Oracle. */
  private int fetchSize = 1_000;

  /** Optional allow-list of source tables. Empty means all eligible tables. */
  private List<String> includeTables = new ArrayList<>();

  /**
   * Source tables that must never be migrated. Exact names are matched case-insensitively; a
   * trailing {@code *} matches every table with that prefix, for example {@code AQ$_*}.
   */
  private List<String> excludeTables = new ArrayList<>();

  /**
   * Optional source-to-target table mapping, for example
   * {@code barge.migration.table-mapping.LEGACY_USERS=app_users}. Unmapped source tables are
   * loaded into a target table with the same lower-case name.
   */
  private Map<String, String> tableMapping = new LinkedHashMap<>();

  /**
   * Optional per-table source-to-target column mapping:
   * {@code barge.migration.column-mapping.LEGACY_USERS.USER_ID=id}. Columns not listed are matched
   * by name, case-insensitively.
   */
  private Map<String, Map<String, String>> columnMapping = new LinkedHashMap<>();

  /**
   * Optional SQL script executed against the target before the load starts. The script runs in one
   * transaction and is typically used to drop indexes and foreign keys for a downtime load.
   */
  private String preLoadSql;

  /**
   * Optional SQL script executed against the target after the load and after the source guard
   * check. It is not executed when the load fails. The script runs in one transaction; statements
   * that cannot run inside a transaction, such as {@code VACUUM}, belong in
   * {@code vacuum-after-load} or in the operator runbook.
   */
  private String postLoadSql;

  /**
   * Optional best-effort compensation script executed against the target when the job fails after a
   * successful pre-load script and before a successful post-load script. Use it to restore
   * constraints or indexes dropped by {@code pre-load-sql}. The script should be idempotent; a
   * failure is logged and attached as a suppressed exception to the original failure.
   */
  private String failureSql;

  /** Truncate target tables before an initial load. Mutually exclusive with resume. */
  private boolean truncateBeforeLoad = false;

  /** Continue an interrupted initial load from the maximum target primary key. */
  private boolean resumeEnabled = false;

  /**
   * When {@code resume-enabled=true} and a target table without a single numeric primary key is
   * non-empty, truncate and reload just that table instead of failing. Default: false.
   */
  private boolean reloadNonResumableTables = false;

  /** Compare source and target aggregate statistics after the load. */
  private boolean validateAfterLoad = true;

  /**
   * Compute a full-table SHA-256 multiset checksum on both sides. This catches value changes,
   * missing/duplicated rows and cases that aggregates cannot distinguish. The check performs a
   * full scan of both the source and the target, so it can roughly double validation time on very
   * large tables.
   */
  private boolean validateChecksums = true;

  /** Fail the job when validation finds a mismatch. */
  private boolean failOnValidationMismatch = true;

  /**
   * Fail planning when an eligible source table has no target table. Disable only when the target
   * schema intentionally contains a subset of the source schema and uncovered tables are expected.
   */
  private boolean failOnMissingTargetTable = true;

  /**
   * Fail planning when a source column has no target column. Disable only when dropping source
   * columns is intentional; when disabled, each skipped column is logged as a warning.
   */
  private boolean failOnMissingTargetColumn = true;

  /**
   * Fail planning when a target column has no source column and would be filled with NULL, a
   * default or an identity value. Default: false, because target-only audit columns are common;
   * every such column is logged as a warning.
   */
  private boolean failOnUnmappedTargetColumn = false;

  /** Fail a job when planning selects no tables. Default: true. */
  private boolean failOnEmptyPlan = true;

  /**
   * Allow loading Oracle TIMESTAMP with fractional precision above 6 into PostgreSQL timestamp,
   * where PostgreSQL rounds to microseconds. Default: false (fail planning instead of losing
   * sub-microsecond digits silently).
   */
  private boolean allowTimestampPrecisionLoss = false;

  /**
   * Allow numeric narrowing or otherwise lossy type mappings detected by planning (for example
   * NUMBER(38,10) into numeric(19,4), or BINARY_DOUBLE into real). Default: false.
   */
  private boolean allowLossyTypeMapping = false;

  /**
   * Include {@code COUNT(DISTINCT column)} in aggregate validation. Disable it for very wide tables
   * where the distinct counts cost more than the extra assurance.
   *
   * @since 0.4.0
   */
  private boolean validateDistinctCounts = true;

  /** Run {@code ANALYZE} on target tables after loading them. */
  private boolean analyzeAfterLoad = true;

  /**
   * Number of parallel key ranges per table during an initial load. Values above {@code 1} split
   * the numeric primary-key space into independent ranges. Requires one extra source and target
   * connection per range. Default: {@code 1} (single stream).
   */
  private int rangeParallelism = 1;

  /**
   * Run {@code VACUUM (ANALYZE)} on every migrated table after the validation phase. A validation
   * mismatch configured as fatal stops the job before vacuum; disabling validation does not.
   */
  private boolean vacuumAfterLoad = false;

  /**
   * Verify that every PostgreSQL identity/sequence column is at or above {@code MAX(column)} after
   * the load. Tables without sequence-backed columns are skipped.
   */
  private boolean validateSequences = true;

  /** Oracle source connection settings. */
  private final Source source = new Source();

  /** Guard that verifies the Oracle source is idle during an initial load. */
  private final SourceGuard sourceGuard = new SourceGuard();

  /** PostgreSQL target connection settings. */
  private final Target target = new Target();

  /** Retry policy for individual chunks. */
  private final Retry retry = new Retry();

  /** Optional migration launch when the host application is ready. */
  private final RunOnStartup runOnStartup = new RunOnStartup();

  /** Audit table bootstrap settings. */
  private final Bootstrap bootstrap = new Bootstrap();

  private final Audit audit = new Audit();

  /** Cross-instance guard that prevents two migrations from running at the same time. */
  private final Lock lock = new Lock();

  @Override
  public void afterPropertiesSet() {
    require(chunkSize >= 1, "barge.migration.chunk-size must be >= 1");
    require(fetchSize >= 1, "barge.migration.fetch-size must be >= 1");
    require(maxLobPageBytes >= 0, "barge.migration.max-lob-page-bytes must be >= 0");
    require(parallelism >= 1, "barge.migration.parallelism must be >= 1");
    require(tableParallelism >= 1, "barge.migration.table-parallelism must be >= 1");
    require(shutdownTimeoutSeconds >= 0,
      "barge.migration.shutdown-timeout-seconds must be >= 0");
    require(rangeLoadTimeoutSeconds >= 0,
      "barge.migration.range-load-timeout-seconds must be >= 0");
    require(retry.getMaxAttempts() >= 1, "barge.migration.retry.max-attempts must be >= 1");
    requirePositiveDuration(retry.getInitialBackoff(),
      "barge.migration.retry.initial-backoff");
    requirePositiveDuration(retry.getMaxBackoff(), "barge.migration.retry.max-backoff");
    require(retry.getMaxBackoff() != null && retry.getInitialBackoff() != null
      && retry.getMaxBackoff().compareTo(retry.getInitialBackoff()) >= 0,
      "barge.migration.retry.max-backoff must be >= initial-backoff");
    require(source.getMaxPoolSize() >= 1, "barge.migration.source.max-pool-size must be >= 1");
    require(target.getMaxPoolSize() >= 1, "barge.migration.target.max-pool-size must be >= 1");
    require(source.getMinIdle() >= 0, "barge.migration.source.min-idle must be >= 0");
    require(target.getMinIdle() >= 0, "barge.migration.target.min-idle must be >= 0");
    require(source.getConnectionTimeout() >= 0,
      "barge.migration.source.connection-timeout must be >= 0");
    require(target.getConnectionTimeout() >= 0,
      "barge.migration.target.connection-timeout must be >= 0");
    require(!truncateBeforeLoad || !resumeEnabled,
      "barge.migration.truncate-before-load and resume-enabled cannot both be enabled");
    require(rangeParallelism >= 1, "barge.migration.range-parallelism must be >= 1");
    require(audit.getTableName() != null && !audit.getTableName().isBlank(),
      "barge.migration.audit.table-name must not be empty");
    require(audit.getTableName().trim().length() <= 55,
      "barge.migration.audit.table-name must be at most 55 characters");
    require(audit.getStaleAfter() != null && !audit.getStaleAfter().isNegative(),
      "barge.migration.audit.stale-after must be >= 0");
    require(audit.getHeartbeatInterval() != null && !audit.getHeartbeatInterval().isNegative(),
      "barge.migration.audit.heartbeat-interval must be >= 0");

    if (target.getUrl() != null && !target.getUrl().isBlank()) {
      long requiredSourceConnections = (long) tableParallelism * rangeParallelism;
      long requiredTargetConnections = (long) tableParallelism * rangeParallelism + 1;

      require(requiredSourceConnections <= source.getMaxPoolSize(),
        "barge.migration.table-parallelism * range-parallelism must be <= "
          + "barge.migration.source.max-pool-size");
      require(requiredTargetConnections <= target.getMaxPoolSize(),
        "barge.migration.table-parallelism * range-parallelism + 1 must be <= "
          + "barge.migration.target.max-pool-size");
    }
  }

  private void requirePositiveDuration(Duration value, String property) {
    require(value != null && !value.isNegative(), property + " must be >= 0");
  }

  private void require(boolean condition, String message) {
    if (!condition) {
      throw new MigrationConfigurationException(message);
    }
  }

  public boolean isEnabled() {
    return enabled;
  }

  public void setEnabled(boolean enabled) {
    this.enabled = enabled;
  }

  public int getChunkSize() {
    return chunkSize;
  }

  public void setChunkSize(int chunkSize) {
    this.chunkSize = chunkSize;
  }

  public long getMaxLobPageBytes() {
    return maxLobPageBytes;
  }

  public void setMaxLobPageBytes(long maxLobPageBytes) {
    this.maxLobPageBytes = maxLobPageBytes;
  }

  public int getParallelism() {
    return parallelism;
  }

  public void setParallelism(int parallelism) {
    this.parallelism = parallelism;
  }

  public int getTableParallelism() {
    return tableParallelism;
  }

  public void setTableParallelism(int tableParallelism) {
    this.tableParallelism = tableParallelism;
  }

  public int getShutdownTimeoutSeconds() {
    return shutdownTimeoutSeconds;
  }

  public void setShutdownTimeoutSeconds(int shutdownTimeoutSeconds) {
    this.shutdownTimeoutSeconds = shutdownTimeoutSeconds;
  }

  public int getRangeLoadTimeoutSeconds() {
    return rangeLoadTimeoutSeconds;
  }

  public void setRangeLoadTimeoutSeconds(int rangeLoadTimeoutSeconds) {
    this.rangeLoadTimeoutSeconds = rangeLoadTimeoutSeconds;
  }

  public int getFetchSize() {
    return fetchSize;
  }

  public void setFetchSize(int fetchSize) {
    this.fetchSize = fetchSize;
  }

  public List<String> getIncludeTables() {
    return includeTables;
  }

  public void setIncludeTables(List<String> includeTables) {
    this.includeTables = includeTables;
  }

  public List<String> getExcludeTables() {
    return excludeTables;
  }

  public void setExcludeTables(List<String> excludeTables) {
    this.excludeTables = excludeTables;
  }

  public Map<String, String> getTableMapping() {
    return tableMapping;
  }

  public void setTableMapping(Map<String, String> tableMapping) {
    this.tableMapping = tableMapping;
  }

  public Map<String, Map<String, String>> getColumnMapping() {
    return columnMapping;
  }

  public void setColumnMapping(Map<String, Map<String, String>> columnMapping) {
    this.columnMapping = columnMapping;
  }

  public String getPreLoadSql() {
    return preLoadSql;
  }

  public void setPreLoadSql(String preLoadSql) {
    this.preLoadSql = preLoadSql;
  }

  public String getPostLoadSql() {
    return postLoadSql;
  }

  public void setPostLoadSql(String postLoadSql) {
    this.postLoadSql = postLoadSql;
  }

  public String getFailureSql() {
    return failureSql;
  }

  public void setFailureSql(String failureSql) {
    this.failureSql = failureSql;
  }

  public boolean isTruncateBeforeLoad() {
    return truncateBeforeLoad;
  }

  public void setTruncateBeforeLoad(boolean truncateBeforeLoad) {
    this.truncateBeforeLoad = truncateBeforeLoad;
  }

  public boolean isResumeEnabled() {
    return resumeEnabled;
  }

  public void setResumeEnabled(boolean resumeEnabled) {
    this.resumeEnabled = resumeEnabled;
  }

  public boolean isReloadNonResumableTables() {
    return reloadNonResumableTables;
  }

  public void setReloadNonResumableTables(boolean reloadNonResumableTables) {
    this.reloadNonResumableTables = reloadNonResumableTables;
  }

  public boolean isValidateAfterLoad() {
    return validateAfterLoad;
  }

  public void setValidateAfterLoad(boolean validateAfterLoad) {
    this.validateAfterLoad = validateAfterLoad;
  }

  public boolean isValidateChecksums() {
    return validateChecksums;
  }

  public void setValidateChecksums(boolean validateChecksums) {
    this.validateChecksums = validateChecksums;
  }

  public boolean isFailOnValidationMismatch() {
    return failOnValidationMismatch;
  }

  public void setFailOnValidationMismatch(boolean failOnValidationMismatch) {
    this.failOnValidationMismatch = failOnValidationMismatch;
  }

  public boolean isFailOnMissingTargetTable() {
    return failOnMissingTargetTable;
  }

  public void setFailOnMissingTargetTable(boolean failOnMissingTargetTable) {
    this.failOnMissingTargetTable = failOnMissingTargetTable;
  }

  public boolean isFailOnMissingTargetColumn() {
    return failOnMissingTargetColumn;
  }

  public void setFailOnMissingTargetColumn(boolean failOnMissingTargetColumn) {
    this.failOnMissingTargetColumn = failOnMissingTargetColumn;
  }

  public boolean isFailOnUnmappedTargetColumn() {
    return failOnUnmappedTargetColumn;
  }

  public void setFailOnUnmappedTargetColumn(boolean failOnUnmappedTargetColumn) {
    this.failOnUnmappedTargetColumn = failOnUnmappedTargetColumn;
  }

  public boolean isFailOnEmptyPlan() {
    return failOnEmptyPlan;
  }

  public void setFailOnEmptyPlan(boolean failOnEmptyPlan) {
    this.failOnEmptyPlan = failOnEmptyPlan;
  }

  public boolean isAllowTimestampPrecisionLoss() {
    return allowTimestampPrecisionLoss;
  }

  public void setAllowTimestampPrecisionLoss(boolean allowTimestampPrecisionLoss) {
    this.allowTimestampPrecisionLoss = allowTimestampPrecisionLoss;
  }

  public boolean isAllowLossyTypeMapping() {
    return allowLossyTypeMapping;
  }

  public void setAllowLossyTypeMapping(boolean allowLossyTypeMapping) {
    this.allowLossyTypeMapping = allowLossyTypeMapping;
  }

  public boolean isValidateDistinctCounts() {
    return validateDistinctCounts;
  }

  public void setValidateDistinctCounts(boolean validateDistinctCounts) {
    this.validateDistinctCounts = validateDistinctCounts;
  }

  public boolean isAnalyzeAfterLoad() {
    return analyzeAfterLoad;
  }

  public void setAnalyzeAfterLoad(boolean analyzeAfterLoad) {
    this.analyzeAfterLoad = analyzeAfterLoad;
  }

  public int getRangeParallelism() {
    return rangeParallelism;
  }

  public void setRangeParallelism(int rangeParallelism) {
    this.rangeParallelism = rangeParallelism;
  }

  public boolean isVacuumAfterLoad() {
    return vacuumAfterLoad;
  }

  public void setVacuumAfterLoad(boolean vacuumAfterLoad) {
    this.vacuumAfterLoad = vacuumAfterLoad;
  }

  public boolean isValidateSequences() {
    return validateSequences;
  }

  public void setValidateSequences(boolean validateSequences) {
    this.validateSequences = validateSequences;
  }

  public Source getSource() {
    return source;
  }

  public SourceGuard getSourceGuard() {
    return sourceGuard;
  }

  public Target getTarget() {
    return target;
  }

  public Retry getRetry() {
    return retry;
  }

  public RunOnStartup getRunOnStartup() {
    return runOnStartup;
  }

  public Bootstrap getBootstrap() {
    return bootstrap;
  }

  public Audit getAudit() {
    return audit;
  }

  public Lock getLock() {
    return lock;
  }

  /** Oracle source connection. */
  public static class Source {

    /** JDBC URL of the Oracle database, for example {@code jdbc:oracle:thin:@//host:1521/FREEPDB1}. */
    private String url;

    /** Oracle user. */
    private String username;

    /** Oracle password. */
    private String password;

    /** Optional Oracle JDBC driver class name. */
    private String driverClassName;

    /** Optional Oracle schema. Defaults to the user name in upper case. */
    private String schema;

    /** Maximum source connection pool size. */
    private int maxPoolSize = 5;

    /** Minimum source connection pool idle size. */
    private int minIdle = 1;

    /** Source connection acquisition timeout in milliseconds. */
    private long connectionTimeout = 30_000;

    public String getUrl() {
      return url;
    }

    public void setUrl(String url) {
      this.url = url;
    }

    public String getUsername() {
      return username;
    }

    public void setUsername(String username) {
      this.username = username;
    }

    public String getPassword() {
      return password;
    }

    public void setPassword(String password) {
      this.password = password;
    }

    public String getDriverClassName() {
      return driverClassName;
    }

    public void setDriverClassName(String driverClassName) {
      this.driverClassName = driverClassName;
    }

    public String getSchema() {
      return schema;
    }

    public void setSchema(String schema) {
      this.schema = schema;
    }

    public int getMaxPoolSize() {
      return maxPoolSize;
    }

    public void setMaxPoolSize(int maxPoolSize) {
      this.maxPoolSize = maxPoolSize;
    }

    public int getMinIdle() {
      return minIdle;
    }

    public void setMinIdle(int minIdle) {
      this.minIdle = minIdle;
    }

    public long getConnectionTimeout() {
      return connectionTimeout;
    }

    public void setConnectionTimeout(long connectionTimeout) {
      this.connectionTimeout = connectionTimeout;
    }
  }

  /**
   * Oracle source guard for downtime-based initial loads.
   *
   * <p>When enabled, the starter checks {@code V$SESSION} for active sessions in the source schema
   * before and after the load and captures {@code V$DATABASE.CURRENT_SCN}. The Oracle user needs
   * {@code SELECT} on {@code V_$SESSION} and {@code V_$DATABASE}. Disable the guard when those
   * grants cannot be provided.
   */
  public static class SourceGuard {

    /** Enable source idle/SCN checks. */
    private boolean enabled = true;

    /** Fail the migration when the source schema has active user sessions. */
    private boolean requireIdle = true;

    /** Capture and log the source SCN before and after the load. */
    private boolean captureScn = true;

    /**
     * Fail when the SCN changed during the load. On by default: a downtime migration must run
     * against a frozen snapshot or an idle source. Disable only when unrelated database activity
     * is known to move the SCN while business tables stay untouched.
     */
    private boolean failOnScnChange = true;

    /**
     * Fail when the SCN cannot be read at all. Off by default: the guard falls back from
     * {@code DBMS_FLASHBACK} to {@code V$DATABASE} and then logs a warning instead of aborting.
     */
    private boolean requireScn = false;

    public boolean isEnabled() {
      return enabled;
    }

    public void setEnabled(boolean enabled) {
      this.enabled = enabled;
    }

    public boolean isRequireIdle() {
      return requireIdle;
    }

    public void setRequireIdle(boolean requireIdle) {
      this.requireIdle = requireIdle;
    }

    public boolean isCaptureScn() {
      return captureScn;
    }

    public void setCaptureScn(boolean captureScn) {
      this.captureScn = captureScn;
    }

    public boolean isFailOnScnChange() {
      return failOnScnChange;
    }

    public void setFailOnScnChange(boolean failOnScnChange) {
      this.failOnScnChange = failOnScnChange;
    }

    public boolean isRequireScn() {
      return requireScn;
    }

    public void setRequireScn(boolean requireScn) {
      this.requireScn = requireScn;
    }
  }

  /**
   * PostgreSQL target. When {@code url} is empty the starter reuses the application's primary
   * {@code DataSource}; {@code datasource-bean-name} selects a specific bean explicitly.
   */
  public static class Target {

    /** Optional name of an existing {@code DataSource} bean to use as the migration target. */
    private String datasourceBeanName;

    /** Optional JDBC URL. When set, a dedicated target {@code DataSource} is created. */
    private String url;

    /** Optional target user, used only together with {@code target.url}. */
    private String username;

    /** Optional target password, used only together with {@code target.url}. */
    private String password;

    /** Optional target JDBC driver class name. */
    private String driverClassName;

    /** Optional PostgreSQL schema. Defaults to the connection's current schema. */
    private String schema;

    /** Maximum target connection pool size. */
    private int maxPoolSize = 5;

    /** Minimum target connection pool idle size. */
    private int minIdle = 1;

    /** Target connection acquisition timeout in milliseconds. */
    private long connectionTimeout = 30_000;

    public String getDatasourceBeanName() {
      return datasourceBeanName;
    }

    public void setDatasourceBeanName(String datasourceBeanName) {
      this.datasourceBeanName = datasourceBeanName;
    }

    public String getUrl() {
      return url;
    }

    public void setUrl(String url) {
      this.url = url;
    }

    public String getUsername() {
      return username;
    }

    public void setUsername(String username) {
      this.username = username;
    }

    public String getPassword() {
      return password;
    }

    public void setPassword(String password) {
      this.password = password;
    }

    public String getDriverClassName() {
      return driverClassName;
    }

    public void setDriverClassName(String driverClassName) {
      this.driverClassName = driverClassName;
    }

    public String getSchema() {
      return schema;
    }

    public void setSchema(String schema) {
      this.schema = schema;
    }

    public int getMaxPoolSize() {
      return maxPoolSize;
    }

    public void setMaxPoolSize(int maxPoolSize) {
      this.maxPoolSize = maxPoolSize;
    }

    public int getMinIdle() {
      return minIdle;
    }

    public void setMinIdle(int minIdle) {
      this.minIdle = minIdle;
    }

    public long getConnectionTimeout() {
      return connectionTimeout;
    }

    public void setConnectionTimeout(long connectionTimeout) {
      this.connectionTimeout = connectionTimeout;
    }
  }

  /** Chunk retry policy. */
  public static class Retry {

    /** Maximum number of attempts for one chunk. */
    private int maxAttempts = 3;

    /** Initial backoff between attempts. */
    private Duration initialBackoff = Duration.ofMillis(500);

    /** Upper bound for exponential backoff. */
    private Duration maxBackoff = Duration.ofSeconds(5);

    public int getMaxAttempts() {
      return maxAttempts;
    }

    public void setMaxAttempts(int maxAttempts) {
      this.maxAttempts = maxAttempts;
    }

    public Duration getInitialBackoff() {
      return initialBackoff;
    }

    public void setInitialBackoff(Duration initialBackoff) {
      this.initialBackoff = initialBackoff;
    }

    public Duration getMaxBackoff() {
      return maxBackoff;
    }

    public void setMaxBackoff(Duration maxBackoff) {
      this.maxBackoff = maxBackoff;
    }
  }

  /** Run the migration once the application is ready. */
  public static class RunOnStartup {

    /** Enable automatic migration on {@code ApplicationReadyEvent}. Default: false. */
    private boolean enabled = false;

    /** Optional single table to migrate. Empty means all eligible tables. */
    private String table;

    /**
     * Run the startup migration synchronously and exit the JVM with 0/1 when it finishes.
     * Intended for one-shot Kubernetes Jobs and CI runners. Default: false.
     */
    private boolean exitAfterCompletion = false;

    public boolean isEnabled() {
      return enabled;
    }

    public void setEnabled(boolean enabled) {
      this.enabled = enabled;
    }

    public String getTable() {
      return table;
    }

    public void setTable(String table) {
      this.table = table;
    }

    public boolean isExitAfterCompletion() {
      return exitAfterCompletion;
    }

    public void setExitAfterCompletion(boolean exitAfterCompletion) {
      this.exitAfterCompletion = exitAfterCompletion;
    }
  }

  /** Audit table settings. */
  public static class Audit {

    /**
     * Audit table name in the target schema. The schema-version table is
     * {@code <table-name>_schema}. Default: {@code migration_job}.
     */
    private String tableName = "migration_job";

    /**
     * Mark jobs that stayed {@code RUNNING} without progress for {@code stale-after} as
     * {@code FAILED} during startup. This cleans up records left by a crashed process.
     *
     * @since 0.4.0
     */
    private boolean recoverStaleJobs = true;

    /**
     * Age after which a {@code RUNNING} audit record is considered stale. Default: 24 hours.
     *
     * @since 0.4.0
     */
    private Duration staleAfter = Duration.ofHours(24);

    /**
     * How often a running job refreshes {@code migration_job.updated_at} while loading, validating
     * or vacuuming. Zero disables the heartbeat. Default: 30 seconds.
     */
    private Duration heartbeatInterval = Duration.ofSeconds(30);

    public String getTableName() {
      return tableName;
    }

    public void setTableName(String tableName) {
      this.tableName = tableName;
    }

    public boolean isRecoverStaleJobs() {
      return recoverStaleJobs;
    }

    public void setRecoverStaleJobs(boolean recoverStaleJobs) {
      this.recoverStaleJobs = recoverStaleJobs;
    }

    public Duration getStaleAfter() {
      return staleAfter;
    }

    public void setStaleAfter(Duration staleAfter) {
      this.staleAfter = staleAfter;
    }

    public Duration getHeartbeatInterval() {
      return heartbeatInterval;
    }

    public void setHeartbeatInterval(Duration heartbeatInterval) {
      this.heartbeatInterval = heartbeatInterval;
    }
  }

  /** Audit table bootstrap. */
  public static class Bootstrap {

    /** Create the audit table on startup. Idempotent. */
    private boolean enabled = true;

    public boolean isEnabled() {
      return enabled;
    }

    public void setEnabled(boolean enabled) {
      this.enabled = enabled;
    }
  }

  /** Cross-instance migration lock. */
  public static class Lock {

    /**
     * Use a PostgreSQL session-level advisory lock to allow only one migration at a time. The lock
     * requires a dedicated session: it is incompatible with pgbouncer transaction pooling, where
     * the backend session can change between transactions. Use session pooling or a direct target
     * connection when the lock is enabled.
     */
    private boolean enabled = true;

    /** Advisory lock key. Must be identical on every application instance. */
    private long key = 7_346_287_123_456_789L;

    public boolean isEnabled() {
      return enabled;
    }

    public void setEnabled(boolean enabled) {
      this.enabled = enabled;
    }

    public long getKey() {
      return key;
    }

    public void setKey(long key) {
      this.key = key;
    }
  }
}
