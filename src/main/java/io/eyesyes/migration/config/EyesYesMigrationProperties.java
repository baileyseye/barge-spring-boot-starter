package io.eyesyes.migration.config;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * Configuration for the EyesYes Oracle to PostgreSQL migration starter.
 *
 * <p>Only {@code eyesyes.migration.source.url}, {@code source.username} and {@code source.password}
 * are mandatory. Everything else has a safe default.
 */
@ConfigurationProperties(prefix = "eyesyes.migration")
public class EyesYesMigrationProperties {

  /** Master switch for the starter. When false no migration infrastructure is created. */
  private boolean enabled = true;

  /**
   * Migration mode: {@code initial-load} (fast insert-only load) or {@code mirror}
   * (insert-or-update by primary key). Default: {@code initial-load}.
   */
  private String mode = "initial-load";

  /** Number of rows read from Oracle and written to PostgreSQL per chunk. */
  private int chunkSize = 5_000;

  /** Number of worker threads used for asynchronous jobs. */
  private int parallelism = 1;

  /** JDBC fetch size used when streaming rows from Oracle. */
  private int fetchSize = 1_000;

  /** Optional allow-list of source tables. Empty means all eligible tables. */
  private List<String> includeTables = new ArrayList<>();

  /** Source tables that must never be migrated. */
  private List<String> excludeTables = new ArrayList<>();

  /** Truncate target tables before an initial load. Mutually exclusive with resume. */
  private boolean truncateBeforeLoad = false;

  /** Continue an interrupted initial load from the maximum target primary key. */
  private boolean resumeEnabled = false;

  /** Compare source and target row counts after the load. */
  private boolean validateAfterLoad = true;

  /** Fail the job when validation finds a row-count mismatch. */
  private boolean failOnValidationMismatch = true;

  /** Run {@code ANALYZE} on target tables after loading them. */
  private boolean analyzeAfterLoad = true;

  /** Oracle source connection settings. */
  private final Source source = new Source();

  /** PostgreSQL target connection settings. */
  private final Target target = new Target();

  /** Retry policy for individual chunks. */
  private final Retry retry = new Retry();

  /** Optional migration launch when the host application is ready. */
  private final RunOnStartup runOnStartup = new RunOnStartup();

  /** Audit table bootstrap settings. */
  private final Bootstrap bootstrap = new Bootstrap();

  /** Optional REST endpoints. */
  private final Web web = new Web();

  /** Cross-instance guard that prevents two migrations from running at the same time. */
  private final Lock lock = new Lock();

  public boolean isEnabled() {
    return enabled;
  }

  public void setEnabled(boolean enabled) {
    this.enabled = enabled;
  }

  public String getMode() {
    return mode;
  }

  public void setMode(String mode) {
    this.mode = mode;
  }

  public int getChunkSize() {
    return chunkSize;
  }

  public void setChunkSize(int chunkSize) {
    this.chunkSize = chunkSize;
  }

  public int getParallelism() {
    return parallelism;
  }

  public void setParallelism(int parallelism) {
    this.parallelism = parallelism;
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

  public boolean isValidateAfterLoad() {
    return validateAfterLoad;
  }

  public void setValidateAfterLoad(boolean validateAfterLoad) {
    this.validateAfterLoad = validateAfterLoad;
  }

  public boolean isFailOnValidationMismatch() {
    return failOnValidationMismatch;
  }

  public void setFailOnValidationMismatch(boolean failOnValidationMismatch) {
    this.failOnValidationMismatch = failOnValidationMismatch;
  }

  public boolean isAnalyzeAfterLoad() {
    return analyzeAfterLoad;
  }

  public void setAnalyzeAfterLoad(boolean analyzeAfterLoad) {
    this.analyzeAfterLoad = analyzeAfterLoad;
  }

  public Source getSource() {
    return source;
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

  public Web getWeb() {
    return web;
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
  }

  /** Audit table bootstrap. */
  public static class Bootstrap {

    /** Create the {@code eyesyes_migration_job} audit table on startup. Idempotent. */
    private boolean enabled = true;

    public boolean isEnabled() {
      return enabled;
    }

    public void setEnabled(boolean enabled) {
      this.enabled = enabled;
    }
  }

  /** Optional REST layer. */
  public static class Web {

    /** Expose migration endpoints. Requires a servlet web application. Default: false. */
    private boolean enabled = false;

    /** Base path of the migration endpoints. */
    private String basePath = "/eyesyes/migration";

    public boolean isEnabled() {
      return enabled;
    }

    public void setEnabled(boolean enabled) {
      this.enabled = enabled;
    }

    public String getBasePath() {
      return basePath;
    }

    public void setBasePath(String basePath) {
      this.basePath = basePath;
    }
  }

  /** Cross-instance migration lock. */
  public static class Lock {

    /** Use a PostgreSQL advisory lock to allow only one migration at a time. */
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
