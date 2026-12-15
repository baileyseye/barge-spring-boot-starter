<p align="center">
  <img src="docs/barge-logo.png" alt="Barge" width="200">
</p>

<h1 align="center">Barge Spring Boot Starter</h1>

**[English](README.md)** · [Русский](README.ru.md)

<p align="left">
  <a href="https://github.com/baileyseye/barge-spring-boot-starter/actions/workflows/ci.yml"><img src="https://github.com/baileyseye/barge-spring-boot-starter/actions/workflows/ci.yml/badge.svg" alt="CI"></a>
  <img src="https://img.shields.io/github/v/release/baileyseye/barge-spring-boot-starter?display_name=tag" alt="Release">
  <a href="https://central.sonatype.com/artifact/io.github.baileyseye/barge-spring-boot-starter"><img src="https://img.shields.io/maven-central/v/io.github.baileyseye/barge-spring-boot-starter.svg?label=Maven%20Central" alt="Maven Central"></a>
  <img src="https://img.shields.io/badge/Java-17%2B-orange?logo=openjdk&logoColor=white" alt="Java 17+">
  <a href="LICENSE"><img src="https://img.shields.io/badge/License-Apache%202.0-blue.svg" alt="License: Apache 2.0"></a>
</p>

<p align="center">One-way Oracle → PostgreSQL data migration for Spring Boot.</p>

Requires Java 17+ and Spring Boot 4.2.x.

A single-jar Spring Boot starter that migrates data from Oracle to PostgreSQL with almost no
application code:

```yaml
barge:
  migration:
    source:
      url: jdbc:oracle:thin:@//oracle-host:1521/FREEPDB1
      username: app
      password: secret
```

That is the whole mandatory configuration. The starter discovers Oracle tables, matches them to
PostgreSQL tables by name, streams rows in chunks, writes them with `COPY`, validates aggregate
statistics and records every job in the `migration_job` audit table.

```
io.github.baileyseye:barge-spring-boot-starter:1.0.0
```

## Features

- Oracle metadata discovery (tables, columns, primary keys).
- Oracle → PostgreSQL type mapping for `NUMBER`, `FLOAT`, `BINARY_FLOAT`/`BINARY_DOUBLE`,
  `VARCHAR2`/`NVARCHAR2`, `CHAR`/`NCHAR`, `CLOB`/`NCLOB`, `BLOB`/`RAW`, `DATE`, `TIMESTAMP`,
  `TIMESTAMP WITH TIME ZONE`, `INTERVAL` and `ROWID`.
- Chunked, keyset-paginated reads from Oracle (forward-only cursor).
- Fast PostgreSQL writes through `COPY`; automatic JDBC batch fallback when the PostgreSQL driver is
  absent.
- CLOB/BLOB values are streamed into `COPY` in single-stream mode; parallel range mode materializes
  one page at a time so LOB locators stay valid after the source connection is released.
- Initial-load only: rows are inserted with `COPY`, and the number of copied rows is verified.
- Strict planning: unmapped source tables/columns, empty plans, unknown Oracle types and narrowing
  numeric/character/timestamp/timezone mappings fail before the load; `runner.plan()` performs the
  same checks as a read-only pre-window dry run.
- Table order derived from PostgreSQL foreign keys; independent tables can be loaded concurrently
  with `table-parallelism`. Cycles between tables are accepted when a pre-load SQL script drops the
  constraints. A self-referencing foreign key is ignored for ordering and logged as a warning.
- Resume an interrupted initial load from `MAX(primary key)`.
- Optional parallel key-range loading with per-range resume.
- Optional source-to-target table and column mapping.
- Optional pre-load and post-load SQL scripts executed against the target.
- Optional `VACUUM (ANALYZE)` after the validation phase.
- Aggregate validation after load: row/non-null/distinct counts, numeric sums, MIN/MAX, text/binary
  length and boolean true-counts. Read-only generated target columns are validated against matching
  source columns too.
- Full-table SHA-256 multiset checksum comparison between source and target, with canonical JSON
  comparison for `json`/`jsonb` targets.
- Identity/sequence position validation against `MAX(column)`.
- Oracle source idle check and SCN capture around the load, with a soft SCN fallback.
- Durable job audit, progress and cancellation.
- No built-in REST layer; `MigrationRunner` is the public control API.
- Every internal bean can be replaced with a user `@Bean`.

## Type support

The built-in reader supports the Oracle types listed above. Values are compared as follows:

- `CHAR`/`NCHAR` trailing padding is normalized only when the target column is also `char`/`nchar`.
  When Oracle `CHAR` is loaded into `text`/`varchar`, the padded value is preserved and compared
  strictly so trailing-space differences are not hidden.
- `RAW` and `BLOB` are compared as bytes; `CLOB` is compared as UTF-8 text.
- `TIMESTAMP WITH TIME ZONE` is compared as an instant, independent of the JDBC session time zone.
- `TIMESTAMP` values are compared at PostgreSQL precision. Oracle `TIMESTAMP` with fractional
  precision above 6 (for example `TIMESTAMP(9)`) is rejected during planning by default because
  PostgreSQL rounds to microseconds; set `allow-timestamp-precision-loss=true` to opt into rounding.
- `INTERVAL DAY TO SECOND` and `INTERVAL YEAR TO MONTH` are compared by normalized duration/period.
- An Oracle `DATE` mapped to a PostgreSQL `date` is loaded and compared at date precision. Oracle
  `DATE` also carries a time component, so map it to `timestamp` (for example with a column
  definition) when the time must be preserved; the checksum then compares the full timestamp.
- An unconstrained Oracle `NUMBER` primary key is accepted for keyset/range/resume when its actual
  `MIN`/`MAX` are integral and fit 64 bits. Declared fractional keys fall back to a single stream
  with a warning; values outside `Long` fail during planning with a clear message.

The following Oracle types are rejected during planning rather than failing in the middle of a
load:

- `XMLTYPE`: the Oracle JDBC driver needs Oracle XDB (`oracle.xdb.XMLType`), which this starter
  does not bundle. Exclude the column or provide a custom `TablePlanner`/`RowReader`; adding XDB
  alone is not enough for the built-in planner.
- `TIMESTAMP WITH LOCAL TIME ZONE`: the built-in mapping cannot preserve both the session-local
  value and a stable instant. Use `TIMESTAMP WITH TIME ZONE` or a custom reader.
- Oracle `ARRAY`, object (`STRUCT`) and `REF` columns: map them to PostgreSQL scalars with a custom
  reader/writer if needed.
- `BFILE`: an external LOB that the built-in reader cannot materialize. Exclude it or provide a
  custom `RowReader`.
- `LONG` and `LONG RAW`: Oracle's legacy types cannot be used in aggregate expressions, so the
  built-in statistics validation cannot query them. Expose them as `CLOB`/`BLOB` through a view or
  use a custom reader and validator.
- Unknown Oracle types (for example `ANYDATA`, `URITYPE`, `UROWID` or user-defined types) are
  rejected by a strict source-type allow-list instead of being silently stringified.

Planning also rejects lossy type mappings unless `allow-lossy-type-mapping=true` is set explicitly:
narrowing `NUMBER` precision/scale, fractional numbers into integer columns, narrowing
`VARCHAR2`/`CHAR` lengths, `BINARY_DOUBLE`/Oracle `FLOAT` into `real`, and `timestamp` ↔
`timestamptz` conversions that drop timezone information. Oracle `DATE`/`TIMESTAMP` into PostgreSQL
`date` is allowed with a warning because time of day is truncated.

PostgreSQL target notes:

- Partitioned tables are discovered through their parent. Child partitions are not listed as
  standalone migration targets; map the source table to the partitioned parent and let PostgreSQL
  route rows into the partitions.
- `bit`/`varbit` target columns are rejected during planning. PostgreSQL JDBC reports both `boolean`
  and `bit` as `Types.BIT`, and the built-in validation cannot distinguish them without the type
  name. Map such columns to `boolean`, `text` or a numeric type, or provide custom planner and
  validators.
- PostgreSQL generated target columns (`GENERATED ALWAYS AS ... STORED`) are never written by
  `COPY`. A same-named source column is kept in the plan as validation-only and compared after load;
  a mismatch fails validation. A generated target column with no source counterpart is logged as a
  warning because PostgreSQL computes it and there is nothing to compare it with.
- A `json`/`jsonb` target column is compared canonically by checksum validation: whitespace, object
  key order and number formatting are normalized before hashing, so `jsonb` canonicalization no
  longer causes false mismatches. Aggregate validation checks row/non-null counts for JSON columns.
- Target-only columns are allowed only when nullable, defaulted or identity columns. They are logged
  as warnings because they will be filled with NULL/default/identity values; set
  `fail-on-unmapped-target-column=true` to make such columns a planning error.

## Compatibility matrix

| Component | Supported / verified |
|---|---|
| Java | Build toolchain 17; CI unit matrix runs on Java 17, 21 and 25 |
| Spring Boot | 4.2.x (built and tested with 4.2.0 / Spring Framework 7.1.0). Boot 3.x and 4.0/4.1 are not supported |
| PostgreSQL target | 15+ expected; CI integration matrix: `postgres:16-alpine` and `postgres:17-alpine` |
| Oracle source | CI: Oracle Free 23ai + ojdbc11 23.26.4.0.0. Expected production matrix: Oracle Database 19c, 21c and 23ai with a matching ojdbc11 build. Oracle 11g/12c use standard SQL features (`ROWNUM`, `V$SESSION`, `DBMS_FLASHBACK`, `DBMS_LOB`, `UTL_RAW`) but are not certified by CI; validate them with a compatible ojdbc8/ojdbc11 driver before the window |
| Optional integrations | PostgreSQL/Oracle drivers, Actuator health and Micrometer are optional (`provided`/`optional` in the POM) |

Integration tests read `BARGE_TEST_POSTGRES_IMAGE` and `BARGE_TEST_ORACLE_IMAGE` to run against another
local image without changing code.

## Public API and stability

The detailed contract is in [`docs/public-api.md`](docs/public-api.md). In short: every public type
in the main jar is covered by the reflection baseline check
(`PublicApiCompatibilityTest`). 1.x keeps existing type/method signatures, record components, enum
constants and configuration defaults; new SPI methods must be `default`; breaking removals happen
only in a major release after a deprecation cycle. `TablePlan`, `ColumnPlan` and `ColumnMetadata`
are public contract records because `TargetWriter` and `MigrationValidator` receive them.
`runner.plan()` is a read-only dry run of the same planning checks.

## Downtime migration runbook

1. Prepare the target schema with Flyway/Liquibase (tables, types, constraints, indexes, generated
   columns). The starter moves data only; it does not migrate Oracle DDL, PL/SQL, triggers, views,
   grants, partitions or Oracle sequences.
2. Stop all source writers (application, schedulers, other schemas with grants, DB links) or take
   one consistent point-in-time snapshot of the whole database/PDB. Prefer a read-only snapshot
   account. With `source-guard.enabled=true` (default) grant `SELECT ON V_$SESSION`, `V_$DATABASE`
   and `EXECUTE ON DBMS_FLASHBACK`; `require-idle=true` and `fail-on-scn-change=true` are the
   defaults.
3. Run `runner.plan()` against the prepared target before the window. It surfaces missing target
   tables/columns, unknown Oracle types, narrowing numeric/character mappings, `TIMESTAMP(>6)`
   precision loss and unmapped target columns without touching data.
4. Rehearse on a production-sized copy and measure the full cycle: load, `post-load-sql`,
   statistics/checksum validation, `ANALYZE` and index rebuild. Tune `chunk-size`,
   `table-parallelism`, `range-parallelism`, `validate-distinct-counts` and pre-load index/FK drops
   to fit the window.
5. Choose recovery behavior: `resume-enabled=true` for tables with a single numeric primary key;
   add `reload-non-resumable-tables=true` when composite/non-numeric-key tables may fail mid-load;
   use `truncate-before-load=true` for a clean reload; configure `failure-sql` to restore objects
   dropped by `pre-load-sql`.
6. Run exactly one migration instance (`parallelism: 1`, Kubernetes `parallelism: 1`). Chunks commit
   independently; completed tables are recorded in `migration_job_table`.
7. Sign off using `migration_job` (`validated`, `validation_summary`, `source_scn`,
   `skipped_objects`) and `migration_job_table` (rows, duration, status, validation details). Run
   business reconciliations (debit=credit, balances, orphan checks) through a custom
   `MigrationValidator`.
8. One-shot mode exits `0` only for `SUCCEEDED` with `validated=true`. If the window fails, restore
   or truncate the target according to the runbook and return traffic to Oracle; the starter does not
   provide online CDC or dual-write.

## Quick start

### 1. Dependency

Gradle:

```kotlin
implementation("io.github.baileyseye:barge-spring-boot-starter:1.0.0")
```

Maven:

```xml
<dependency>
  <groupId>io.github.baileyseye</groupId>
  <artifactId>barge-spring-boot-starter</artifactId>
  <version>1.0.0</version>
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

barge:
  migration:
    source:
      url: jdbc:oracle:thin:@//localhost:1521/FREEPDB1
      username: app
      password: secret
```

### 4. Run

```yaml
barge:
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
barge:
  migration:
    run-on-startup:
      enabled: true
      # table: APP_USERS   # optional; empty means all tables
```

Migration runs asynchronously after `ApplicationReadyEvent`, so application startup is not blocked.
A PostgreSQL session-level advisory lock guarantees that only one instance migrates at a time. The
lock is held on a dedicated connection; between chunks the starter verifies that the connection is
still alive and, if the lock was lost, reconnects and re-acquires the same key. When another
instance took the lock in the meantime, the job fails instead of continuing without cross-instance
protection.

The session-level lock is incompatible with pgbouncer transaction pooling (and similar
transaction-level poolers): the backend session can change between transactions, so the lock may
disappear while the migration continues. For pgbouncer use session pooling or a direct target
connection for the migration, or disable `lock.enabled` and enforce single-instance execution
externally. This matters for Kubernetes deployments, where a pod restart is the usual failure
recovery path.

### 3. Custom REST in the host application

The starter deliberately ships no web layer. If an application needs HTTP control, it can build a
thin controller over `MigrationRunner` and protect it with its own security configuration:

```java
@RestController
@RequestMapping("/admin/migration")
class MigrationAdminController {

  private final MigrationRunner runner;

  MigrationAdminController(MigrationRunner runner) {
    this.runner = runner;
  }

  @PostMapping("/run")
  JobSnapshot run(@RequestParam(required = false) String table) {
    String jobId = table == null ? runner.runAsync() : runner.runAsync(table);
    return runner.getJob(jobId);
  }

  @GetMapping("/status/{jobId}")
  JobSnapshot status(@PathVariable String jobId) {
    return runner.getJob(jobId);
  }
}
```

Authentication, authorization, rate limiting and network exposure are entirely the host
application's responsibility.

## Configuration reference

All properties are under `barge.migration`.

| Property | Default | Description |
|---|---|---|
| `enabled` | `true` | Master switch for the whole starter |
| `chunk-size` | `5000` | Rows per read/write chunk |
| `max-lob-page-bytes` | `67108864` | Approximate memory budget for one materialized parallel range page; `0` disables the guard |
| `parallelism` | `1` | Worker threads for async jobs |
| `table-parallelism` | `1` | Independent tables at the same foreign-key level loaded concurrently |
| `shutdown-timeout-seconds` | `30` | How long shutdown and range-worker cleanup after a failure wait |
| `range-load-timeout-seconds` | `0` | Maximum wait for all ranges of one table; `0` means no limit |
| `fetch-size` | `1000` | Oracle JDBC fetch size |
| `include-tables` | empty | Allow-list of source tables; empty means all |
| `exclude-tables` | empty | Tables to skip; supports a trailing `*` prefix pattern |
| `table-mapping.<SOURCE>` | none | Load a source table into a differently named target table |
| `column-mapping.<SOURCE>.<SOURCE_COL>` | none | Map a source column to a target column |
| `pre-load-sql` | none | Target SQL script executed before the load |
| `post-load-sql` | none | Target SQL script executed after the load and source guard |
| `failure-sql` | none | Best-effort compensation script when the job fails after pre-load SQL |
| `truncate-before-load` | `false` | Truncate target tables before an initial load |
| `resume-enabled` | `false` | Continue from `MAX(primary key)` |
| `reload-non-resumable-tables` | `false` | With resume, truncate and reload non-empty tables that have no single numeric primary key |
| `range-parallelism` | `1` | Parallel key ranges per table; `1` keeps a single stream |
| `validate-after-load` | `true` | Compare source and target aggregates |
| `validate-checksums` | `true` | Compare full-table SHA-256 multiset checksums (full scan of both sides) |
| `validate-distinct-counts` | `true` | Include `COUNT(DISTINCT column)` in aggregate validation |
| `validate-sequences` | `true` | Verify identity/sequence `last_value >= MAX(column)` |
| `fail-on-validation-mismatch` | `true` | Fail the job when validation differs |
| `fail-on-missing-target-table` | `true` | Fail planning when an eligible source table has no target table |
| `fail-on-missing-target-column` | `true` | Fail planning when a source column has no target column |
| `fail-on-unmapped-target-column` | `false` | Fail planning when a target-only column would be filled with NULL/default/identity |
| `fail-on-empty-plan` | `true` | Fail a job that selects no tables |
| `allow-timestamp-precision-loss` | `false` | Allow Oracle `TIMESTAMP(>6)` rounding to PostgreSQL microseconds |
| `allow-lossy-type-mapping` | `false` | Allow narrowing/lossy source→target type mappings detected by planning |
| `analyze-after-load` | `true` | Run `ANALYZE` on every loaded table |
| `vacuum-after-load` | `false` | Run `VACUUM (ANALYZE)` after the validation phase |
| `source.url` | none | **Required.** Oracle JDBC URL |
| `source.username` | none | **Required.** Oracle user |
| `source.password` | none | **Required.** Oracle password |
| `source.driver-class-name` | auto | Oracle driver class |
| `source.schema` | username | Oracle schema |
| `source.max-pool-size` | `5` | Source pool size (Hikari, when available) |
| `source.min-idle` | `1` | Source pool minimum idle |
| `source.connection-timeout` | `30000` | Source pool timeout, ms |
| `source-guard.enabled` | `true` | Check the Oracle source around the load |
| `source-guard.require-idle` | `true` | Fail when the source schema has active user sessions |
| `source-guard.capture-scn` | `true` | Capture and log the Oracle SCN |
| `source-guard.require-scn` | `false` | Fail when the SCN cannot be read; `false` logs a warning and continues |
| `source-guard.fail-on-scn-change` | `true` | Fail when the SCN changed during the load or validation |
| `target.datasource-bean-name` | none | Reuse a specific `DataSource` bean |
| `target.url` | none | Create a dedicated target DataSource |
| `target.username` / `password` | none | Used with `target.url` |
| `target.driver-class-name` | auto | PostgreSQL driver class |
| `target.schema` | current schema | PostgreSQL schema |
| `target.max-pool-size` | `5` | Target pool size |
| `target.min-idle` | `1` | Target pool minimum idle |
| `target.connection-timeout` | `30000` | Target pool timeout, ms |
| `retry.max-attempts` | `3` | Attempts per chunk; keyset chunks are reconciled by target key count, tables without a numeric PK use one attempt |
| `retry.initial-backoff` | `500ms` | Initial retry pause |
| `retry.max-backoff` | `5s` | Maximum retry pause |
| `run-on-startup.enabled` | `false` | Start a job on `ApplicationReadyEvent` |
| `run-on-startup.table` | none | Restrict startup job to one table |
| `run-on-startup.exit-after-completion` | `false` | Run synchronously, close the context and `System.exit(0/1)` |
| `bootstrap.enabled` | `true` | Create the audit table on startup |
| `audit.table-name` | `migration_job` | Audit table name in the target schema; per-table details use `<name>_table`, schema version uses `<name>_schema` |
| `audit.recover-stale-jobs` | `true` | Mark abandoned `RUNNING` audit records as `FAILED` on startup |
| `audit.stale-after` | `24h` | Age after which a `RUNNING` audit record is considered abandoned |
| `audit.heartbeat-interval` | `30s` | How often a running job refreshes `updated_at` during load/validation/vacuum; `0` disables |
| `lock.enabled` | `true` | PostgreSQL session-level advisory migration lock (requires session pooling or a direct connection) |
| `lock.key` | `7346287123456789` | Advisory lock key, identical on all instances |

If `source.url` is empty the application fails with a clear configuration error instead of silently
doing nothing.

### Source guard

The default `initial-load` assumes the source is stopped. Before the load the starter counts active
user sessions in the Oracle source schema and fails if any exist. After the load it checks again and
captures the source SCN. This requires:

```sql
GRANT SELECT ON SYS.V_$SESSION TO <oracle_user>;
GRANT SELECT ON SYS.V_$DATABASE TO <oracle_user>;
-- or, where available:
GRANT SELECT_CATALOG_ROLE TO <oracle_user>;
```

SCN changes fail the job by default (`source-guard.fail-on-scn-change=true`). The SCN is checked
after the load and again after validation, and the captured value is stored in the audit table
(`migration_job.source_scn`). Disable the guard with `source-guard.enabled=false` only when reading
an immutable snapshot where the required grants cannot be provided.

The idle check is scoped to the configured source schema. A session connected to another schema can
still write to the same tables; the SCN check is the global signal and is fatal by default. Make
sure the source schema is the only writer or migrate from a frozen snapshot.

The guard is a safety check, not a replacement for a real downtime window. It queries `V$SESSION`
on the current instance, so an `INACTIVE` session with an open transaction and sessions on other RAC
instances are not detected. The SCN is captured for comparison only; the reader does not perform a
flashback/`AS OF SCN` consistent read. Stop all source writers before relying on the result. For a
downtime contract, take one consistent point-in-time snapshot of the whole database/PDB rather than
separate per-table exports.

When capturing the SCN, the guard first calls `DBMS_FLASHBACK.GET_SYSTEM_CHANGE_NUMBER`, then falls
back to `SELECT CURRENT_SCN FROM V$DATABASE`. If both fail and `source-guard.require-scn=false` (the
default), it logs a warning and continues without an SCN; `require-scn=true` keeps the strict
behaviour and aborts the job. The active-session check is never weakened by this fallback.

## Pre/post-load SQL

For a downtime migration the target schema often needs preparation before the load and restoration
afterwards. Configure either or both scripts:

```yaml
barge:
  migration:
    pre-load-sql: classpath:sql/drop-constraints.sql
    post-load-sql: file:/opt/migration/recreate-indexes.sql
```

`classpath:` and `file:` resources are supported. Each script is read as UTF-8, a leading BOM is
removed, and the whole script runs in one target transaction. Use pre-load SQL to drop indexes and
foreign keys, and post-load SQL to recreate them. Because the script is transactional, do not put
`CREATE INDEX CONCURRENTLY` or `VACUUM` in it; use an ordinary `CREATE INDEX` for a downtime load and
`vacuum-after-load` for vacuuming.

The post-load script runs only after the tables have loaded and the source guard has passed. A failed
or cancelled load never triggers it automatically.

Because pre-load SQL commits before the first COPY, a later failure can leave the target without the
constraints or indexes it dropped. Configure `failure-sql` for best-effort compensation:

```yaml
barge:
  migration:
    pre-load-sql: classpath:sql/drop-constraints.sql
    post-load-sql: classpath:sql/recreate-indexes.sql
    failure-sql: classpath:sql/recreate-indexes.sql
```

`failure-sql` runs only when pre-load SQL succeeded, post-load SQL did not complete, and the job then
failed. Keep it idempotent (`DROP INDEX IF EXISTS`, `CREATE INDEX IF NOT EXISTS`); a compensation
failure is logged and attached as a suppressed exception to the original migration error, which is
still rethrown. This remains best-effort: a process crash between pre-load SQL and compensation needs
the operator runbook.

The target state is validated before the pre-load script runs. If a table is not empty and neither
truncation nor resume is enabled, the job fails before any constraint is dropped. Truncation, when
enabled, happens after the pre-load script.

The phase order is: advisory lock, source capture, planning, target state validation, pre-load SQL,
target truncation (only when enabled), loading, source verification, post-load SQL, validation,
vacuum.

`VACUUM` must run outside a transaction. The engine calls it that way; if a host application invokes
`MigrationRunner` inside its own `@Transactional` boundary, the PostgreSQL writer fails with a clear
configuration error instead of a confusing server-side `VACUUM cannot run inside a transaction`
message.

## Table and column mapping

Source and target names often differ. Both mappings are case-insensitive:

```yaml
barge:
  migration:
    table-mapping:
      LEGACY_USERS: app_users
    column-mapping:
      LEGACY_USERS:
        USER_ID: id
        FULL_NAME: name
```

- Tables absent from `table-mapping` are loaded into a target table with the same lower-case name.
- `include-tables` and `exclude-tables` always match the **source** name.
- A target column absent from source is allowed only when it is nullable, has a default, or is an
  identity column. Each such column is logged as a warning; set
  `fail-on-unmapped-target-column=true` to fail instead.
- A source column absent from target fails planning by default (`fail-on-missing-target-column=true`)
  so data cannot be dropped silently. Set it to `false` only when dropping columns is intentional;
  each skipped column is then logged as a warning. An integer source primary key still fails with a
  dedicated message so keyset pagination and target references are never broken silently.
- An eligible source table absent from target fails planning by default
  (`fail-on-missing-target-table=true`); use `exclude-tables` for intentionally excluded tables.
  Unknown `include-tables` names also fail planning.
- The job also fails when a mapping points to a missing target table or column, when a column
  mapping references a source column that does not exist, when two source columns map to one target
  column, or when two source tables map to the same target table.
- A `table-mapping` or `column-mapping` key for a source table that does not exist logs a warning;
  keys for excluded tables are not applied.
- Target table and column names must match the unquoted SQL identifier pattern
  `[A-Za-z_][A-Za-z0-9_$]*`. Quoted identifiers with non-ASCII characters, a leading digit or
  embedded spaces are rejected deliberately: every identifier is interpolated into generated SQL,
  and the whitelist keeps that path injection-safe. Map such objects to a valid unquoted name
  instead.

## Parallel loading

Independent tables at the same foreign-key dependency level can be loaded concurrently with
`table-parallelism` (default `1`, sequential). Tables that reference each other are still loaded
level by level, parents before children:

```yaml
barge:
  migration:
    table-parallelism: 4
```

`table-parallelism * range-parallelism` must fit into `source.max-pool-size`, and
`table-parallelism * range-parallelism + 1` must fit into `target.max-pool-size` when a dedicated
`target.url` is configured (the `+1` is the advisory-lock connection).

`range-parallelism` splits the numeric primary-key space of one table into independent ranges and
loads them concurrently:

```yaml
barge:
  migration:
    range-parallelism: 4
    chunk-size: 5000
```

Each range resumes from its own `MAX(key)` inside the target when `resume-enabled=true`, so a failed
parallel load can simply be restarted. Tables without a single numeric primary key are always loaded
as a single stream. The feature needs a reader that implements `RangeRowReader` and a writer that
supports range resume; the built-in Oracle reader and PostgreSQL writer do. Custom beans without that
support are detected and loaded with one stream, with a warning.

Ranges are split by key span. The loader does not run a pre-flight `COUNT(*)` just to size the worker
pool: empty ranges cost one indexed page query, while a count is pure overhead on large tables. A
heavily skewed key distribution can still make parallelism uneven; use a custom reader or
`range-parallelism: 1` for such tables.

With a dedicated `target.url`, `table-parallelism * range-parallelism` must fit into
`source.max-pool-size`, while `table-parallelism * range-parallelism + 1` must fit into
`target.max-pool-size` (the extra connection is held by the advisory lock); configuration validation
fails otherwise. When the target DataSource is shared, these pool checks are skipped; the starter logs
a warning that the advisory lock holds one connection and the shared pool must provide enough
connections for all workers plus a spare for audit and validation. Progress and audit updates are
throttled to about one write per second, so reported progress and ETA are approximate.

Parallel ranges materialize each page in memory before the source connection is released. Large LOBs
can therefore multiply memory by `range-parallelism` and `chunk-size`. `max-lob-page-bytes` (default
64 MB) is reserved before a LOB is materialized, so an oversized LOB fails with an actionable error
instead of risking an `OutOfMemoryError`; reduce `chunk-size`/`range-parallelism` or load LOB-heavy
tables as a single stream (`range-parallelism: 1`).

Chunk retries are reconciled for numeric-key tables: before a retry writes again, the writer counts
rows in `(after, lastKey]` on the target. If the previous attempt committed but the client lost the
commit response, the retry skips the duplicate write. Tables without a single numeric primary key
and custom writers that do not implement `TargetWriter.countKeysBetween` use one attempt, because a
blind retry would not be idempotent.

Normal range loading is **not** bounded by `shutdown-timeout-seconds`: a slow but progressing table is
allowed to finish. Set `range-load-timeout-seconds` to a positive value if you want a hard upper bound
on all ranges of one table; the default `0` means no limit. `shutdown-timeout-seconds` only bounds the
cleanup wait after a failure or cancellation.

On failure or cancellation the loader interrupts the range workers and waits up to
`shutdown-timeout-seconds` for them to stop. If a worker still does not terminate, the job fails with
an explicit error, skips `failure-sql` compensation, and deliberately keeps the PostgreSQL advisory
lock until the JVM exits, so a second migration cannot start while the old worker may still be
writing. Restart the process after that error.

## Sequence validation

After the load the starter verifies that every identity/sequence column reported by the target
writer is at or above `MAX(column)`. A table is skipped when it has no sequence-backed columns or
when the configured writer does not expose sequence values. Set `validate-sequences=false` to
disable the check; checksum validation is independent and can stay enabled.

Sequence restart only moves a sequence forward. It never rewinds a sequence that is already ahead,
and an empty table leaves the sequence untouched. Negative keys are safe with the default sequence
start: the sequence can continue at `1` because that is already above the loaded maximum. A
`MAX(column)` of `Long.MAX_VALUE` (or a value beyond the sequence's maximum) fails the job with an
actionable message instead of overflowing; set the sequence manually in that case.

## Migration behavior

- Target tables must be empty unless `truncate-before-load` or `resume-enabled` is set.
- Rows are inserted; `COPY` is used when PostgreSQL JDBC is present, and the number of copied rows is
  compared with the chunk size. Without the PostgreSQL driver the writer falls back to JDBC batch
  inserts and verifies the real update counts returned by the driver.
- Each chunk is committed in its own target transaction; this is the resume boundary and limits peak
  write throughput. Validation runs after all chunks, so a job that fails validation or is cancelled
  after loading leaves already committed rows in the target; use `truncate-before-load`/`resume-enabled`
  and a clean target for a retry.
- Without a connection pool on the classpath, the starter logs a warning and falls back to
  `DriverManagerDataSource`; every chunk then opens a new physical connection. Add
  `spring-boot-starter-jdbc` or another pooled `DataSource` in production.
- Checksum validation reads the full source and target tables. With `validate-checksums=true`
  (default), plan for roughly twice the read I/O of the load; disable it when aggregate validation
  is sufficient. The additive multiset hash detects accidental corruption, not a malicious writer.
- Aggregate validation includes `COUNT(DISTINCT column)` by default. On wide tables set
  `validate-distinct-counts=false`; the remaining row/non-null/sum/min/max checks stay enabled.
- Source and target validation scans run sequentially, source first. The starter does not parallelize
  them, to avoid doubling the load on both databases.
- `json`/`jsonb` values are compared canonically by checksum validation (whitespace, object key
  order and number formatting are normalized); aggregate validation checks row/non-null counts.
- Read-only generated target columns that have a matching source column are validated after load;
  a computed-value mismatch fails validation.
- `runner.plan()` / `runner.plan(table)` builds the same planning result without reading rows or
  writing the target. Run it before the downtime window to surface coverage and type errors early.
- A heartbeat refreshes `migration_job.updated_at` during long loads, validation and vacuuming, so
  stale-job recovery does not mark a live long-running validation as failed.
- Per-table load results are written to `<audit.table-name>_table`; validation writes per-table
  details there and a job-level `validation_summary`; planning warnings for skipped objects are
  stored in `skipped_objects`.
- Advisory lock verification checks `pg_locks` for the lock key, not only `Connection.isValid`, so
  a lock released manually on a live connection is detected and re-acquired or reported.
- Validation checks cancellation before and after the validator runs; cancellation during a long
  full-table scan is observed when the scan returns.
- A job with no selected tables fails by default (`fail-on-empty-plan=true`); the previous warning-
  only behavior is available with `fail-on-empty-plan=false`.
- `runAsync` submits to a bounded queue (100 jobs). When it is full, the call fails with a
  `MigrationConflictException` and the rejected attempt is recorded in the audit table.
- Identity/sequence values are moved past `MAX(id)` after the load and verified by default.
- `resume-enabled=true` continues from `MAX(primary key)`; tables without a single numeric primary
  key must be empty, or use `reload-non-resumable-tables=true` to truncate and reload only those
  tables on a retry. Resume assumes the target already contains a contiguous prefix of the key
  range: a gap below `MAX(primary key)` is not detected unless checksum validation is enabled.
- Keyset pagination needs a numeric primary key that fits in 64 bits. For `NUMBER` keys with
  precision above 18, the planner checks the actual `MIN`/`MAX`; the table is accepted when every
  value fits `Long`, otherwise planning fails with an actionable error. Custom `MetadataProvider`
  implementations that do not expose the range keep the conservative declared-precision rejection.
- `post-load-sql` is not executed when the load fails. `vacuum-after-load` runs after the validation
  phase and also runs when `validate-after-load=false`; a validation mismatch that is configured as
  fatal stops the job before vacuum.
- One-shot mode exits `0` only when the job status is `SUCCEEDED` and validation passed
  (`report.validated() == true`). A non-fatal validation mismatch (`fail-on-validation-mismatch=false`)
  or disabled validation exits `1`; the audit table stores `validated` and `source_scn` for sign-off.
- Built-in validation compares source and target values; it does not know financial business
  invariants. Add a `MigrationValidator` bean (compose it with
  `CompositeMigrationValidator` if the built-ins must stay) for checks such as debit=credit, balance
  reconstruction, orphan rows or account-level reconciliations.

## Deployment recipes

### One-shot Kubernetes Job / Jenkins

A runner application enables both flags:

```yaml
spring:
  main:
    web-application-type: none

barge:
  migration:
    source:
      url: ${SOURCE_URL}
      username: ${SOURCE_USER}
      password: ${SOURCE_PASSWORD}
      schema: ${SOURCE_SCHEMA}
    include-tables:
      - APP_USERS
      - APP_ORDERS
    resume-enabled: true          # or truncate-before-load: true; not both
    validate-after-load: true
    fail-on-validation-mismatch: true
    source-guard:
      enabled: true
      require-idle: true
      fail-on-scn-change: true
    run-on-startup:
      enabled: true
      exit-after-completion: true
```

The runner app is a normal Spring Boot application. The starter is a library and does not ship a
main class or the database drivers.

Kubernetes Job:

```yaml
apiVersion: batch/v1
kind: Job
metadata:
  name: barge-migration
spec:
  parallelism: 1
  completions: 1
  backoffLimit: 0
  template:
    spec:
      restartPolicy: Never
      terminationGracePeriodSeconds: 300
      containers:
        - name: barge
          image: registry.example.com/barge-runner:1.0.0
          envFrom:
            - secretRef:
                name: barge-secrets      # SOURCE_URL, SOURCE_USER, SOURCE_PASSWORD
            - configMapRef:
                name: barge-config       # SOURCE_SCHEMA
```

- Keep `parallelism: 1` and `completions: 1`; the advisory lock allows one migration at a time.
- `terminationGracePeriodSeconds` must exceed the longest chunk plus `shutdown-timeout-seconds`.
  On SIGTERM the starter cancels between chunks and releases the lock before the JVM exits.
- A retry needs `resume-enabled=true` (continue from `MAX(key)`) or `truncate-before-load=true`
  (clean reload). With neither, a non-empty target fails fast with a clear error.
- `backoffLimit: 0` is often the right first choice: inspect the failed Job, fix the cause, and
  re-run explicitly instead of blind retries.

Jenkins:

```groovy
withEnv(['SOURCE_URL=...', 'SOURCE_SCHEMA=APP']) {
  withCredentials([usernamePassword(credentialsId: 'barge-db',
                                    usernameVariable: 'SOURCE_USER',
                                    passwordVariable: 'SOURCE_PASSWORD')]) {
    sh './gradlew clean bootJar'
    sh 'java -jar build/libs/barge-runner.jar'
  }
}
```

The JVM exits `0` only when the migration status is `SUCCEEDED` and validation passed; a fatal
validation mismatch, a non-fatal mismatch (`fail-on-validation-mismatch=false`), disabled validation,
a lock conflict or a failed SQL script exits `1`. Validation details remain in `report.validated`
and the audit table's `validated` column.

### HTTP endpoint (single instance)

The starter deliberately ships no web layer. In a single-instance application, add a thin controller:

```java
@RestController
@RequestMapping("/admin/migrations")
class MigrationController {

  private final MigrationRunner runner;

  MigrationController(MigrationRunner runner) {
    this.runner = runner;
  }

  @PostMapping
  ResponseEntity<JobSnapshot> start() {
    String jobId = runner.runAsync();
    return ResponseEntity.accepted().body(runner.getJob(jobId));
  }

  @GetMapping("/{jobId}")
  JobSnapshot status(@PathVariable String jobId) {
    return runner.getJob(jobId);
  }

  @DeleteMapping("/{jobId}")
  JobSnapshot cancel(@PathVariable String jobId) {
    return runner.cancel(jobId);
  }
}
```

- Keep `parallelism: 1`: the starter is built for one active migration and a global advisory lock.
- `runAsync` returns immediately; never call `runAll()` from an HTTP request thread.
- `getJob` falls back to the audit table after a restart. `cancel` works on the instance that owns
  the job; this recipe assumes one replica.
- Protect the endpoint with Spring Security. The starter has no authentication and never proxies
  source credentials.
- Map `MigrationConflictException` to `409`, `MigrationJobNotFoundException` to `404`,
  `MigrationConfigurationException` to `400`, and `MigrationValidationException` to `422`.
- A full async queue also returns `MigrationConflictException`; the rejected attempt is recorded in
  the audit table.

### Troubleshooting

| Symptom | Check |
|---|---|
| `Another migration is already running (PostgreSQL advisory lock is held)` | another runner holds `lock.key`; wait or stop it, do not start a parallel Job |
| `Target table ... is not empty` | choose `truncate-before-load` or `resume-enabled`; they are mutually exclusive |
| `Unable to check active Oracle sessions` | grant `SELECT ON V_$SESSION` / `V_$DATABASE` or disable `source-guard.require-idle` |
| `Primary key ... exceeds the 64-bit range` | actual MIN/MAX do not fit `Long`; use a narrower key or a custom reader |
| Job exits `1` after validation | `fail-on-validation-mismatch=true` made the mismatch fatal; read `report`/audit `error_message` |
| SIGTERM kills a long migration | increase `terminationGracePeriodSeconds`; use `resume-enabled` so a restart continues |
| Audit table cannot be created | the target user lacks DDL; pre-create the table and set `bootstrap.enabled=false` |

## Metrics and health

Both integrations are optional and activate only when the corresponding classes and beans exist:

- Micrometer: point a `MeterRegistry` bean at the application; the starter publishes
  `barge.migration.jobs{status=...}`, `barge.migration.rows.loaded` and
  `barge.migration.duration`.
- Actuator: with `spring-boot-health` on the classpath (brought in by the Actuator starter), an
  `bargeMigrationHealthIndicator` checks Oracle and PostgreSQL with `SELECT 1`.

The starter does not pull either dependency transitively.

## Overriding beans

Every internal component is created with `@ConditionalOnMissingBean`. Define a bean of the same
type to replace it:

```java
@Configuration
class MigrationOverrides {

  /** Custom source metadata (for example, a restricted catalog view). */
  @Bean
  MetadataProvider metadataProvider(DataSource oracleSourceDataSource,
                                    JdbcTemplate oracleSourceJdbcTemplate,
                                    BargeMigrationProperties properties) {
    return new MyCatalogMetadataProvider(oracleSourceDataSource, oracleSourceJdbcTemplate, properties);
  }
}
```

Replaceable types: `MetadataProvider`, `RowReader`, `TargetWriter`, `TablePlanner`,
`MigrationValidator`, `OracleSourceGuard`, `ChunkRetryExecutor`, `MigrationAuditRepository`,
`MigrationEngine`, `MigrationRunner`, and `TaskExecutor` named `migrationJobExecutor`.

`OracleToPostgresTypeMapper` is a standalone helper for generating DDL from Oracle metadata. It is
not consulted by the data pipeline, because target tables must already exist; overriding that bean
does not change a migration. Unconstrained Oracle `NUMBER` (unknown scale `-127`) maps to unbounded
`numeric`, Oracle `FLOAT`/`REAL`/`DOUBLE PRECISION` map to `numeric` to avoid precision loss,
`BINARY_FLOAT`/`BINARY_DOUBLE` map to `real`/`double precision`, and Oracle `DATE` maps to
`timestamp` so its time component is preserved.

## Audit table

Created idempotently in the target schema:

```sql
CREATE TABLE IF NOT EXISTS migration_job (
  job_id VARCHAR(64) PRIMARY KEY,
  mode VARCHAR(32) NOT NULL,
  status VARCHAR(32) NOT NULL,
  requested_table VARCHAR(255),
  current_table VARCHAR(255),
  tables_total INTEGER,
  tables_completed INTEGER NOT NULL DEFAULT 0,
  rows_loaded BIGINT NOT NULL DEFAULT 0,
  error_message TEXT,
  validated BOOLEAN,
  source_scn BIGINT,
  validation_summary TEXT,
  skipped_objects TEXT,
  started_at TIMESTAMP WITH TIME ZONE NOT NULL,
  finished_at TIMESTAMP WITH TIME ZONE,
  updated_at TIMESTAMP WITH TIME ZONE NOT NULL
);

CREATE TABLE IF NOT EXISTS migration_job_table (
  job_id VARCHAR(64) NOT NULL,
  table_name VARCHAR(255) NOT NULL,
  source_table VARCHAR(255),
  rows_loaded BIGINT NOT NULL DEFAULT 0,
  duration_ms BIGINT NOT NULL DEFAULT 0,
  status VARCHAR(32) NOT NULL,
  validated BOOLEAN,
  validation_details TEXT,
  error_message TEXT,
  updated_at TIMESTAMP WITH TIME ZONE NOT NULL,
  PRIMARY KEY (job_id, table_name)
);
```

The table name is configurable with `barge.migration.audit.table-name` (default `migration_job`);
the per-table table is `<table-name>_table` and the schema-version table is `<table-name>_schema`
(current schema version 3). Startup applies idempotent `ALTER TABLE ... ADD COLUMN IF NOT EXISTS`
upgrades, so an audit table created by an older version remains usable. `validated` records whether
post-load validation passed, `source_scn` records the Oracle SCN captured at job start,
`validation_summary` stores PASSED/FAILED/SKIPPED details and `skipped_objects` stores planning
warnings when strict coverage is relaxed. Audit `error_message` redacts PostgreSQL COPY values and
is truncated to 4000 characters. With `audit.recover-stale-jobs=true` (default), startup marks
`RUNNING` rows whose `updated_at` is older than `audit.stale-after` (default 24 hours) as `FAILED`,
so a crashed process does not leave a permanently active-looking job; the running job refreshes
`updated_at` every `audit.heartbeat-interval` (default 30s). A version newer than the starter
supports fails with a clear error instead of writing into an unknown schema. When
`bootstrap.enabled=false`, create the three audit tables (using the DDL above with the configured
name) before the first run.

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

## Testing

The Testcontainers suite is part of the starter repository and runs in the maintainer CI. It is **not**
published inside the starter jar, so applications that add the dependency do not download or run
those tests. Consumers verify their own schema and data with their own tests or a one-shot Job.

From this repository (Docker required):

```bash
./gradlew test             # unit and auto-configuration tests
./gradlew integrationTest  # Oracle Database Free + PostgreSQL Testcontainers
```

The integration suite exercises real Oracle/PostgreSQL behavior: the type matrix including
`CHAR`, `RAW`, `CLOB`/`BLOB`, `TIMESTAMP WITH TIME ZONE` and intervals, parallel range loading with
LOBs, chunking, COPY, aggregate validation, full checksums, JSON canonicalization, generated-column
validation, resume, mid-load failure recovery, composite-key reload, identity restart, parallel
table loading and audit-schema upgrades. The CI integration matrix runs Oracle Database Free 23
against PostgreSQL 16 and 17 (`BARGE_TEST_POSTGRES_IMAGE`/`BARGE_TEST_ORACLE_IMAGE` can override
images locally); verify the configured ojdbc driver against your own Oracle 11g/12c/19c version
before the migration window. The `consumer-smoke` CI job publishes the starter to `mavenLocal` and
builds a temporary consumer project against the published artifact, covering POM, optional
dependencies and auto-configuration from a consumer's point of view.

## Versioning and compatibility

The project follows Semantic Versioning. Public API changes are documented in
[CHANGELOG.md](CHANGELOG.md) and [`docs/public-api.md`](docs/public-api.md). Starting with 1.0.0,
public signatures and configuration defaults are frozen for 1.x; breaking changes require a major
release after deprecation, and binary/source compatibility is checked by the API baseline test.
The jar declares `Automatic-Module-Name: io.github.baileyseye.migration`.

### Spring Boot compatibility

| Spring Boot | Starter | Status |
|---|---|---|
| 4.2.x | 1.0.x | Supported. Built and tested with 4.2.0 / Spring Framework 7.1.0. |
| 4.2.x | 0.3.x-0.5.x | Previous releases on the same Boot 4.2 baseline; upgrade to 1.0.0 for strict planning and audit v3. |
| 3.5.x and earlier | 0.1.x | Legacy line. Public OSS security fixes for Spring 6.2/Boot 3.5 ended, so 0.1.x keeps the known Spring and Actuator CVEs. |

Boot 4.0/4.1 are not covered by CI. The published POM declares 4.2.0, so use the 4.2.x line.

0.2.0 is a breaking change: Boot 4 moved `DataSourceAutoConfiguration`/`DataSourceBuilder` to
`spring-boot-jdbc` and the Actuator health API to `spring-boot-health`. The starter follows the new
packages; applications on Boot 3.5 must stay on 0.1.x and plan an upgrade.

0.3.0 changes the key lookups on the `TargetWriter` and `RangeRowReader` SPIs from a
`Long.MIN_VALUE` sentinel to `OptionalLong`, and adds a default `AdvisoryLock.verify()` method.
Custom implementations need to return `OptionalLong.empty()` for an empty table or range; the
default `verify()` keeps existing lock implementations source-compatible.

0.3.1 is a patch release for the advisory-lock reconnection path: cleanup is null-safe when the
lock cannot be re-acquired, the resolved-table cache is refreshed for every planning run, and a
full async queue reports the same clear conflict to the caller, the audit table and the in-memory
job state.

The published POM declares explicit versions for its four API dependencies (Spring Boot
autoconfigure 4.2.0, Spring Boot JDBC 4.2.0, Spring JDBC 7.1.0, SLF4J 2.0.20) and for the optional
integrations (ojdbc11 23.26.4.0.0, PostgreSQL 42.7.15, Spring Boot Health 4.2.0, Micrometer
1.18.0). It does **not** import `spring-boot-dependencies`. A starter must not constrain the
consumer's whole Boot dependency graph; use your application's own Spring Boot BOM and let normal
dependency resolution pick the highest version. The optional integrations stay `provided`/`optional`
in the POM and are never pulled transitively.

## Build and publish

```bash
./gradlew build                  # unit tests, jar, sources jar and javadoc jar
./gradlew integrationTest        # Testcontainers: Oracle Database Free -> PostgreSQL (Docker required)
./gradlew publishToMavenLocal    # install the current snapshot locally
./gradlew publish                # publish a Maven Central compatible staging repository
./gradlew bundleRelease          # build build/central-bundle/*.zip
```

`./gradlew build` also runs `integrationTest`; the Testcontainers test is skipped automatically when
Docker is unavailable. Checkstyle runs as part of `check`. Dependency versions are pinned by
`gradle.lockfile`; update them intentionally with `./gradlew dependencies --write-locks`.

The `publish` task writes to `build/staging-repo`. `bundleRelease` zips it for the Maven Central
Portal. Configure GPG signing with Gradle properties:

```properties
signingKey=<ascii-armored-key>
signingPassword=<passphrase>
```

For a tagged release the GitHub Actions workflow `.github/workflows/release.yml` runs the signed
build, uploads the bundle as an artifact, submits it to the Central Portal with
`publishingType=AUTOMATIC` when `CENTRAL_TOKEN` is configured, and creates a GitHub Release from the
matching `CHANGELOG.md` section (generated notes as a fallback). A manual `workflow_dispatch` run
builds and uploads the bundle but does not create a release page because it has no tag. Required
repository secrets:

- `SIGNING_KEY`: ASCII-armored GPG private key;
- `SIGNING_PASSWORD`: GPG passphrase;
- `CENTRAL_TOKEN`: Central Portal user token.

The POM already contains license, SCM and developer metadata. The release version is taken from the
`v*` tag (or the `version` input for manual runs) through `-PreleaseVersion`.

## Repository layout

```
src/main/java/io/github/baileyseye/migration
├── config/     properties + auto-configuration + startup hooks
├── core/       metadata, type mapping, readers, writers, planner, validation, engine
└── job/        runner, job state, audit repository

src/test/java  unit tests + Testcontainers integration test
docs/          public API/compatibility policy and branding assets
```

## License

Apache License 2.0. See [LICENSE](LICENSE).
