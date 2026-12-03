# EyesYes Oracle Migration Starter

A single-jar Spring Boot starter that migrates data from Oracle to PostgreSQL with almost no
application code:

```yaml
eyesyes:
  migration:
    source:
      url: jdbc:oracle:thin:@//oracle-host:1521/FREEPDB1
      username: app
      password: secret
```

That is the whole mandatory configuration. The starter discovers Oracle tables, matches them to
PostgreSQL tables by name, streams rows in chunks, writes them with `COPY`, validates row counts and
records every job in the `eyesyes_migration_job` audit table.

```
io.eyesyes:eyesyes-oracle-migration-starter:0.1.0-SNAPSHOT
```

## Features

- Oracle metadata discovery (tables, columns, primary keys).
- Oracle → PostgreSQL type mapping, including `NUMBER`, `VARCHAR2`, `CLOB`, `BLOB`, `DATE`,
  `TIMESTAMP WITH TIME ZONE`, `XMLTYPE`, `ROWID`.
- Chunked, keyset-paginated reads from Oracle (forward-only cursor).
- Fast PostgreSQL writes through `COPY`; automatic JDBC batch fallback when the PostgreSQL driver is
  absent.
- `initial-load` (insert-only) and `mirror` (insert-or-update by primary key) modes.
- Table order derived from PostgreSQL foreign keys.
- Resume an interrupted initial load from `MAX(primary key)`.
- Row-count validation after load.
- Durable job audit, progress and cancellation.
- Optional REST endpoints.
- Every internal bean can be replaced with a user `@Bean`.

## Quick start

### 1. Dependency

Gradle:

```kotlin
implementation("io.eyesyes:eyesyes-oracle-migration-starter:0.1.0-SNAPSHOT")
```

Maven:

```xml
<dependency>
  <groupId>io.eyesyes</groupId>
  <artifactId>eyesyes-oracle-migration-starter</artifactId>
  <version>0.1.0-SNAPSHOT</version>
</dependency>
```

### 2. Drivers

The Oracle driver has a restrictive license, so it is **optional** and is never pulled transitively.
Add it yourself, together with the PostgreSQL driver:

```kotlin
runtimeOnly("com.oracle.database.jdbc:ojdbc11")
runtimeOnly("org.postgresql:postgresql")
```

```xml
<dependency>
  <groupId>com.oracle.database.jdbc</groupId>
  <artifactId>ojdbc11</artifactId>
  <scope>runtime</scope>
</dependency>
<dependency>
  <groupId>org.postgresql</groupId>
  <artifactId>postgresql</artifactId>
  <scope>runtime</scope>
</dependency>
```

### 3. Minimal configuration

```yaml
spring:
  datasource:                       # the starter reuses this DataSource for PostgreSQL
    url: jdbc:postgresql://localhost:5432/app
    username: postgres
    password: postgres

eyesyes:
  migration:
    source:
      url: jdbc:oracle:thin:@//localhost:1521/FREEPDB1
      username: app
      password: secret
```

### 4. Run

```yaml
eyesyes:
  migration:
    run-on-startup:
      enabled: true
```

or inject the runner:

```java
@Service
public class MigrationLauncher {

  private final MigrationRunner runner;

  public MigrationLauncher(MigrationRunner runner) {
    this.runner = runner;
  }

  public void migrateEverything() {
    MigrationReport report = runner.runAll();
  }

  public String migrateOneTableInBackground() {
    return runner.runAsync("APP_USERS");
  }
}
```

## Three ways to start a migration

### 1. Programmatic

| Method | Result |
|---|---|
| `runner.runAll()` | Synchronous migration of all eligible tables |
| `runner.run("APP_USERS")` | Synchronous migration of one table |
| `runner.runAsync()` | Job id, migration continues on the job executor |
| `runner.runAsync("APP_USERS")` | Job id for one table |
| `runner.getJob(jobId)` | Current progress/status |
| `runner.getStatus(jobId)` | `RUNNING`, `SUCCEEDED`, `FAILED`, `CANCELLED` |
| `runner.cancel(jobId)` | Request cancellation between chunks |
| `runner.listJobs(20)` | Audit history |

### 2. On application startup

```yaml
eyesyes:
  migration:
    run-on-startup:
      enabled: true
      # table: APP_USERS   # optional; empty means all tables
```

Migration runs asynchronously after `ApplicationReadyEvent`, so application startup is not blocked.
A PostgreSQL session-level advisory lock guarantees that only one instance migrates at a time.

### 3. REST API (optional)

```yaml
eyesyes:
  migration:
    web:
      enabled: true
      base-path: /eyesyes/migration
```

| Method | Path | Purpose |
|---|---|---|
| `POST` | `/eyesyes/migration/run` | Start async migration (`?table=NAME` optional) |
| `GET` | `/eyesyes/migration/status/{jobId}` | Job progress |
| `GET` | `/eyesyes/migration/tables` | Source tables |
| `GET` | `/eyesyes/migration/jobs?limit=20` | Recent jobs |
| `POST` | `/eyesyes/migration/jobs/{jobId}/cancel` | Cancel a running job |

The REST layer is a thin facade; all logic lives in the core.

## Configuration reference

All properties are under `eyesyes.migration`.

| Property | Default | Description |
|---|---|---|
| `enabled` | `true` | Master switch for the whole starter |
| `mode` | `initial-load` | `initial-load` (insert) or `mirror` (upsert by PK) |
| `chunk-size` | `5000` | Rows per read/write chunk |
| `parallelism` | `1` | Worker threads for async jobs |
| `fetch-size` | `1000` | Oracle JDBC fetch size |
| `include-tables` | empty | Allow-list of source tables; empty means all |
| `exclude-tables` | empty | Tables to skip |
| `truncate-before-load` | `false` | Truncate target tables before an initial load |
| `resume-enabled` | `false` | Continue from `MAX(primary key)` |
| `validate-after-load` | `true` | Compare source and target row counts |
| `fail-on-validation-mismatch` | `true` | Fail the job when counts differ |
| `analyze-after-load` | `true` | Run `ANALYZE` on every loaded table |
| `source.url` | — | **Required.** Oracle JDBC URL |
| `source.username` | — | **Required.** Oracle user |
| `source.password` | — | **Required.** Oracle password |
| `source.driver-class-name` | auto | Oracle driver class |
| `source.schema` | username | Oracle schema |
| `source.max-pool-size` | `5` | Source pool size (Hikari, when available) |
| `source.min-idle` | `1` | Source pool minimum idle |
| `source.connection-timeout` | `30000` | Source pool timeout, ms |
| `target.datasource-bean-name` | — | Reuse a specific `DataSource` bean |
| `target.url` | — | Create a dedicated target DataSource |
| `target.username` / `password` | — | Used with `target.url` |
| `target.driver-class-name` | auto | PostgreSQL driver class |
| `target.schema` | current schema | PostgreSQL schema |
| `target.max-pool-size` | `5` | Target pool size |
| `target.min-idle` | `1` | Target pool minimum idle |
| `target.connection-timeout` | `30000` | Target pool timeout, ms |
| `retry.max-attempts` | `3` | Attempts per chunk |
| `retry.initial-backoff` | `500ms` | Initial retry pause |
| `retry.max-backoff` | `5s` | Maximum retry pause |
| `run-on-startup.enabled` | `false` | Start a job on `ApplicationReadyEvent` |
| `run-on-startup.table` | — | Restrict startup job to one table |
| `bootstrap.enabled` | `true` | Create the audit table on startup |
| `web.enabled` | `false` | Expose REST endpoints |
| `web.base-path` | `/eyesyes/migration` | REST base path |
| `lock.enabled` | `true` | PostgreSQL advisory migration lock |
| `lock.key` | `7346287123456789` | Advisory lock key, identical on all instances |

If `source.url` is empty the application fails with a clear configuration error instead of silently
doing nothing.

## Migration modes

### `initial-load`

- Target tables must be empty unless `truncate-before-load` or `resume-enabled` is set.
- Rows are inserted; `COPY` is used when PostgreSQL JDBC is present.
- Identity/sequence values are moved past `MAX(id)` after the load.
- `resume-enabled=true` continues from `MAX(primary key)`; tables without a single numeric primary
  key must be empty.

### `mirror`

- Rows are upserted with `INSERT ... ON CONFLICT (primary key) DO UPDATE`.
- Requires a primary key in the target.
- Existing rows are updated, new rows are inserted, missing rows are not deleted.
- Suitable for a repeated sync of a stable schema.

## Overriding beans

Every internal component is created with `@ConditionalOnMissingBean`. Define a bean of the same
type to replace it:

```java
@Configuration
class MigrationOverrides {

  /** Custom type mapping. */
  @Bean
  OracleToPostgresTypeMapper oracleToPostgresTypeMapper() {
    return new OracleToPostgresTypeMapper() {
      @Override
      public String map(ColumnMetadata column) {
        if ("JSON_DOC".equalsIgnoreCase(column.name())) {
          return "jsonb";
        }
        return super.map(column);
      }
    };
  }

  /** Custom source metadata (for example, a restricted catalog view). */
  @Bean
  MetadataProvider metadataProvider(DataSource oracleSourceDataSource,
                                    JdbcTemplate oracleSourceJdbcTemplate,
                                    EyesYesMigrationProperties properties) {
    return new MyCatalogMetadataProvider(oracleSourceDataSource, oracleSourceJdbcTemplate, properties);
  }
}
```

Replaceable types: `OracleToPostgresTypeMapper`, `MetadataProvider`, `RowReader`, `TargetWriter`,
`TablePlanner`, `MigrationValidator`, `ChunkRetryExecutor`, `MigrationAuditRepository`,
`MigrationEngine`, `MigrationRunner`, and `TaskExecutor` named `migrationJobExecutor`.

## Audit table

Created idempotently in the target schema:

```sql
CREATE TABLE IF NOT EXISTS eyesyes_migration_job (
  job_id VARCHAR(64) PRIMARY KEY,
  mode VARCHAR(32) NOT NULL,
  status VARCHAR(32) NOT NULL,
  requested_table VARCHAR(255),
  current_table VARCHAR(255),
  tables_total INTEGER,
  tables_completed INTEGER NOT NULL DEFAULT 0,
  rows_loaded BIGINT NOT NULL DEFAULT 0,
  error_message TEXT,
  started_at TIMESTAMP WITH TIME ZONE NOT NULL,
  finished_at TIMESTAMP WITH TIME ZONE,
  updated_at TIMESTAMP WITH TIME ZONE NOT NULL
);
```

## Schema expectations

The starter migrates **data**. Target tables must already exist (for example, created by Flyway or
Liquibase). The target table for source table `APP_USERS` is expected to be `app_users`; column
names are matched case-insensitively.

## Oracle driver licensing

Oracle JDBC drivers are distributed under the Oracle Free Use Terms and Conditions / OTN license.
This project does not bundle or transitively depend on an Oracle driver. The dependency is declared
as `<optional>true</optional>` in the published POM; each consumer must obtain and add `ojdbc11`
(or a compatible driver) themselves and comply with Oracle's terms.

The PostgreSQL driver is optional for the same "bring your own driver" reason, although its license
is permissive.

## Build and publish

```bash
./gradlew build                  # unit tests, jar, sources jar and javadoc jar
./gradlew integrationTest        # Testcontainers: Oracle XE -> PostgreSQL (Docker required)
./gradlew publishToMavenLocal    # install 0.1.0-SNAPSHOT locally
./gradlew publish                # publish a Maven Central compatible staging repository
```

`./gradlew build` also runs `integrationTest`; the Testcontainers test is skipped automatically when
Docker is unavailable.

The `publish` task writes to `build/staging-repo`. That directory is a signed bundle source for the
Maven Central Portal. Configure GPG signing with Gradle properties:

```properties
signingKey=<ascii-armored-key>
signingPassword=<passphrase>
```

The POM already contains license, SCM and developer metadata; replace the placeholder SCM URL with
the real repository URL before the first central release.

## Repository layout

```
src/main/java/io/eyesyes/migration
├── config/     properties + auto-configuration + startup hooks
├── core/       metadata, type mapping, readers, writers, planner, validation, engine
├── job/        runner, job state, audit repository
└── web/        optional REST controller

src/test/java  unit tests + Testcontainers integration test
samples/       standalone consumer example (not part of the build)
```

## License

Apache License 2.0. See [LICENSE](LICENSE).
