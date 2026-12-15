# Changelog

All notable changes to this project are documented here. The format follows
[Keep a Changelog](https://keepachangelog.com/en/1.1.0/), and the project uses
[Semantic Versioning](https://semver.org/).

## [1.0.0] - 2026-12-15

### Fixed

- Strict planning coverage: eligible source tables without a target table and source columns without a
  target column fail by default instead of being skipped silently (`fail-on-missing-target-table`,
  `fail-on-missing-target-column`); unknown `include-tables` names fail; target-only columns are
  logged and can be made fatal with `fail-on-unmapped-target-column`.
- An empty migration plan now fails by default (`fail-on-empty-plan=true`) instead of succeeding with
  zero tables.
- Oracle source columns use a strict type allow-list: unknown `OTHER`/user-defined types such as
  `ANYDATA` are rejected during planning instead of being stringified by the generic reader.
- `OracleToPostgresTypeMapper`: unconstrained Oracle `NUMBER` (unknown scale `-127`) maps to unbounded
  `numeric` instead of invalid/catastrophic `numeric(38,-127)`; Oracle `FLOAT`/`REAL`/`DOUBLE PRECISION`
  map to `numeric` instead of `real`; Oracle `DATE` maps to `timestamp`.
- Planning rejects narrowing numeric/character mappings, fractional-to-integer, `BINARY_DOUBLE`/
  Oracle `FLOAT` to `real`, timestamp/timezone lossy mappings, and `TIMESTAMP(>6)` precision loss
  unless `allow-lossy-type-mapping` / `allow-timestamp-precision-loss` is set explicitly.
- Generated target columns are validated against matching source columns (mismatch fails validation);
  generated columns without a source counterpart are warned about.
- Checksum validation compares `json`/`jsonb` targets canonically (whitespace, key order and number
  formatting normalized) instead of textually.
- `CHAR` trailing-space comparison is only normalized when the target column is `char`/`nchar`;
  `CHAR -> text` is compared strictly and padding differences are no longer masked.
- Source guard SCN changes fail by default (`source-guard.fail-on-scn-change=true`), and the guard is
  verified again after validation.
- One-shot mode exits `0` only when status is `SUCCEEDED` and `report.validated()` is true.
- Audit errors redact PostgreSQL COPY values and are truncated to 4000 characters.
- Advisory lock verification checks `pg_locks` for the lock key instead of relying only on
  `Connection.isValid`, so a manually released lock is detected and re-acquired or reported.

### Added

- Audit schema version 3: job-level `validated`, `source_scn`, `validation_summary`,
  `skipped_objects` and per-table `<audit.table-name>_table` with rows, duration, status,
  validation details and error; idempotent upgrade from older schemas. `JobSnapshot` exposes the
  validation summary and skipped objects.
- `MigrationRunner.plan()` / `plan(table)` for a read-only pre-window dry run of planning checks.
- `table-parallelism` for concurrent loading of independent tables at the same foreign-key level;
  pool-size validation accounts for `table-parallelism * range-parallelism + 1`.
- `reload-non-resumable-tables` to truncate and reload only non-empty tables without a single numeric
  primary key when `resume-enabled=true` is used for retry.
- `audit.heartbeat-interval` (default 30s) to refresh `migration_job.updated_at` during long load,
  validation and vacuum phases so stale-job recovery does not mark a live job as failed.
- Public API and compatibility policy in `docs/public-api.md` plus `PublicApiCompatibilityTest`
  with a committed reflection baseline.
- Consumer-contract CI job that publishes the starter to `mavenLocal` and builds a temporary
  consumer project against the published artifact, including POM/optional dependencies and
  auto-configuration.
- Compatibility matrix: PostgreSQL 16/17 integration matrix, configurable `BARGE_TEST_*_IMAGE`
  variables, documented Java/Spring Boot/Oracle matrix.
- Failure-recovery integration coverage for mid-load target failure + resume and composite-key
  reload; unit coverage for table-parallel failure, cancellation during validation, heartbeat,
  lock ownership detection and audit v3.
- Downtime migration runbook and limitation list in README.

### Changed

- Public records gained compatible components: `ColumnMetadata.generated`,
  `TablePlan.validationOnlyColumns` (with the old constructors retained) and
  `JobSnapshot.validated`/`sourceScn`/`validationSummary`/`skippedObjects` (old constructors
  retained).
- `source-guard.fail-on-scn-change` now defaults to `true`; `table-parallelism`,
  `reload-non-resumable-tables` and `audit.heartbeat-interval` defaults are documented.
- Version bumped to 1.0.0; README dependency examples and compatibility tables updated.

### Removed

- `samples/demo-app` was removed; consumer-contract verification uses an internal test fixture and a
  temporary CI project instead of a user-facing demo application.

## [0.5.0] - 2026-12-12

Prepared in the repository; not published to Maven Central yet.

### Fixed

- JDBC metadata discovery filters `getColumns`/`getTables` rows by exact table and schema names.
  A table name containing `_` or `%` no longer merges columns from similarly named tables.
- Unconstrained Oracle `NUMBER` primary keys are treated as integer keys when their actual MIN/MAX are
  integral and fit 64 bits. `NUMBER` keys with fractional values or values beyond `Long` are rejected
  during planning instead of silently disabling keyset/range/resume with a misleading "no primary
  key" message.
- PostgreSQL partitioned tables are discovered as targets. The partitioned parent is listed, while
  child partitions are excluded so a migration writes through the parent instead of into a partition.
- Target `bit`/`varbit` columns are rejected during planning with an actionable message instead of
  failing aggregate validation with a PostgreSQL `CASE` type error. Boolean detection now
  distinguishes `bool`/`boolean` from `bit`/`varbit`.
- PostgreSQL generated target columns (`GENERATED ALWAYS AS ... STORED`) are excluded from target
  metadata. A same-named source column is skipped instead of failing `COPY` with
  `column ... is a generated column`; target validation also no longer compares generated values.
- Oracle `BFILE`, `REF`, `LONG` and `LONG RAW` columns are rejected during planning instead of
  failing later in `COPY` or aggregate validation.
- Checksum validation hashes binary-to-text values without `String.valueOf(Blob)` and handles
  `T`/`F`/`YES`/`NO` boolean spellings consistently with the COPY formatter.
- Sequence discovery and restart use exact target table/column names and quoted relation names, so
  mixed-case target schemas no longer silently skip sequence handling.
- Self-referencing foreign keys are no longer treated as a table cycle. The self-edge is logged and
  ignored for table ordering; a forward reference may still need `pre-load-sql`.
- Audit and in-memory job progress are monotonic: `updateProgress` uses `GREATEST`, the completed-table
  counter is advanced before the final progress write, and `MigrationJobState` never decreases
  `rowsLoaded`.
- The audit status index name is derived from `audit.table-name`. Multiple audit tables in one
  schema now each get their own index.
- The parallel-range LOB budget is checked before a LOB is materialized, so one oversized LOB is
  rejected before its full content is allocated.
- Runtime hints use the `ClassLoader` passed to the registrar.
- An empty plan reports `validated=false` and logs a warning naming the configuration to check,
  instead of silently succeeding with zero tables (`include-tables` typos are now visible).
- Chunk retries add up to 25% jitter, so parallel range workers do not retry in lockstep.
- Reusing a shared target `DataSource` logs the extra advisory-lock connection requirement.

### Added

- A planning warning when checksum validation is enabled for a target `json`/`jsonb` column, because
  `jsonb` canonicalizes whitespace and key order and can produce false checksum mismatches.

### Changed

- `bit`/`varbit` target columns must be mapped to `boolean`, text or numeric; the built-in writer
  and validators no longer accept them.
- PostgreSQL child partitions are no longer valid standalone migration targets. Map the source table
  to the partitioned parent.
- Range splitting remains key-span based. The starter does not run a pre-flight `COUNT(*)` just to
  size the worker pool: empty ranges cost one indexed page query, and a pre-flight count is pure
  overhead on large tables. Heavily skewed keys can still load unevenly; use a custom reader or
  `range-parallelism: 1` for such tables.
- Resume from `MAX(primary key)` is documented as assuming a contiguous target prefix; a gap below
  the maximum is not detected when checksum validation is disabled.
- The README documents partitioned targets, self-referencing foreign keys, JSON/JSONB checksum
  limits, shared-pool sizing and the remaining validation/COPY tradeoffs.

## [0.4.0] - 2026-12-12

### Fixed

- Parallel range loading no longer skips the `Long.MIN_VALUE` key or creates overlapping ranges near
  `Long.MAX_VALUE`; range arithmetic uses `BigInteger` and the lower bound is nullable.
- Numeric values stored into `boolean` columns use the whole value instead of the overflowing
  `intValue()`: `0.5` and `2^32` become `true`, while `0`/`-0.0` stay `false`; `NaN` is rejected.
- Cancellation is checked before the advisory lock, pre-load SQL and `TRUNCATE`, so a queued job that
  is cancelled before it starts does not touch the target.
- Retried keyset chunks are reconciled by counting rows in `(after, lastKey]` on the target. A commit
  whose response was lost no longer causes a duplicate write; non-keyset tables and custom writers
  without reconciliation use one attempt.
- Sequence restart only advances a sequence, never rewinds one that is already ahead, leaves an empty
  table untouched, handles negative keys with the default sequence start and fails with an actionable
  message at `Long.MAX_VALUE`.
- Validation normalizes Oracle `TIMESTAMP(9)` values to PostgreSQL microseconds, trims `CHAR` padding
  on both sides of aggregate validation and includes `TIMESTAMPTZ` in aggregate SQL.
- Audit write failures no longer mask the original migration error or leave the in-memory job
  `RUNNING`. Startup marks abandoned `RUNNING` audit records as `FAILED` after
  `audit.stale-after`.
- `NUMBER(p,-s)` maps to `numeric(p,s)` instead of an overflowing `smallint`.

### Added

- `max-lob-page-bytes` bounds a materialized parallel range page and fails with an actionable error
  instead of risking an `OutOfMemoryError` on LOB-heavy tables.
- `validate-distinct-counts=false` allows skipping `COUNT(DISTINCT ...)` aggregate checks on wide
  tables.
- `audit.recover-stale-jobs` and `audit.stale-after` control stale audit cleanup.
- Single-stream loads throttle audit progress updates; range loads already did.
- `RangeRowReader` gained a nullable `afterKey` overload, and `TargetWriter` gained
  `countKeysBetween`/`supportsChunkReconciliation` default methods, without breaking existing custom
  implementations.
- Integration coverage for the minimum `Long` key, negative/ahead/`Long.MAX_VALUE` sequences,
  nanosecond timestamps, `CHAR` to text targets, stale audit records and the LOB page budget.

### Changed

- The consumer-smoke CI job derives the starter version from `gradle.properties` instead of
  hardcoding it, so the demo always builds against the version published to mavenLocal.
- `retry.max-attempts` is effectively one for tables without a numeric primary key and for writers
  that cannot reconcile a retried chunk.
- `OracleToPostgresTypeMapper` is documented as a standalone DDL helper: the data pipeline uses
  target table metadata and does not consult the mapper.
- Startup and shutdown comments in the README now describe the real boundaries of the source guard:
  it checks active sessions on the current instance and only compares the SCN; it is not an
  `AS OF SCN` consistent read.

## [0.3.2] - 2026-12-08

### Fixed

- One-shot jobs exit `0` when validation mismatches are configured as non-fatal
  (`fail-on-validation-mismatch=false`); fatal mismatches still exit `1`.
- SIGTERM/context shutdown cancels a running one-shot migration between chunks and waits up to
  `shutdown-timeout-seconds` before the process exits.

### Changed

- `NUMBER(19)` primary keys are accepted when their actual `MIN`/`MAX` fit in 64 bits; custom
  `MetadataProvider` implementations keep the conservative declared-precision check.
- The audit table name is configurable with `barge.migration.audit.table-name`; the version table is
  `<name>_schema`.
- The source guard logs a one-time warning when `require-idle` is schema-scoped and SCN changes are
  non-fatal.
- The demo and integration tests use `gvenzl/oracle-free:23-slim` and `postgres:17-alpine`; the demo
  source PDB is `FREEPDB1`.
- Integration tests use the `testcontainers-oracle-free` module instead of the legacy Oracle XE
  container.

## [0.3.1] - 2026-12-07

### Fixed

- Advisory-lock cleanup is null-safe after a failed re-acquisition, so the original
  `MigrationConflictException`/`TargetAccessException` is preserved instead of being masked by a
  `NullPointerException`.
- The resolved target-table cache is refreshed on every `listTables()` planning call, so a writer
  bean reused across migrations does not keep stale names.
- A full async job queue uses the same clear conflict message for the caller, the audit row and the
  in-memory job state.
- Clarified the `OptionalLong` javadoc for tables and ranges that contain only null keys.

## [0.3.0] - 2026-12-07

### Added

- Advisory-lock liveness checks between chunks. If the dedicated PostgreSQL connection dies, the
  writer reconnects and re-acquires the lock; when another instance already owns it, the job fails
  instead of continuing without cross-instance protection.
- CI matrix on Java 17, 21 and 25, plus a consumer smoke test that builds `samples/demo-app` against
  the locally published starter artifact.
- Unit coverage for advisory-lock re-acquisition, real JDBC batch counts and the full async job
  queue.

### Changed

- **Breaking for custom SPIs:** `TargetWriter.maxKey`/`maxKeyBetween` and
  `RangeRowReader.minKey`/`maxKey` return `OptionalLong` instead of using `Long.MIN_VALUE` as an
  empty sentinel. `AdvisoryLock` gained a default no-op `verify()` method, so existing custom lock
  implementations remain source-compatible.
- Checksum sums are now masked to exactly 256 bits, matching the documented multiset-hash
  construction.
- Reflective Oracle/PostgreSQL method lookups are cached instead of resolved for every value or
  chunk.
- Row keys are resolved once per chunk for COPY and batch writes, keeping the case-insensitive
  fallback out of the per-row hot path.
- Resolved target table names are cached for the lifetime of the writer instead of rescanning the
  PostgreSQL catalog on every metadata call.
- A full async job queue now fails with a clear `MigrationConflictException`; the rejected attempt is
  still recorded in the audit table.
- The release workflow creates a GitHub Release for every `v*` tag from the matching section of this
  file, in addition to the Central Portal upload (generated notes are the fallback).
- Version references and the sample consumer point to 0.3.0.

### Fixed

- The `DriverManagerDataSource` fallback now logs a warning with the underlying cause instead of
  silently switching to an unpooled DataSource.
- The JDBC batch fallback returns the update counts reported by the driver (counting
  `SUCCESS_NO_INFO` as one row) instead of assuming the chunk size.
- The checksum javadoc no longer claims a 256-bit sum while computing an unbounded
  `BigInteger` addition.

### Documentation

- Added pgbouncer transaction-pooling and Kubernetes notes for the session-level advisory lock.
- Documented the two full scans implied by `validate-checksums=true` and the fact that the additive
  multiset hash detects accidental corruption, not a malicious writer.
- Documented Oracle `DATE` → PostgreSQL `date` precision loss and the unquoted-identifier
  restriction.

## [0.2.0] - 2026-12-07

### Security

- Moved to Spring Boot 4.2.0 / Spring Framework 7.1.0, which contain the public OSS fixes for the
  Spring Framework 6.2 CVEs (CVE-2026-59283, CVE-2026-59374, CVE-2026-59282, CVE-2026-47886,
  CVE-2026-59431, CVE-2026-59430) and the Actuator CVEs (CVE-2026-59378, CVE-2026-59413,
  CVE-2026-59409, CVE-2026-59372). The corresponding 6.2.x and 3.5.x fixes are Enterprise Support
  Only and are not available to public Maven consumers.
- PostgreSQL JDBC in tests and the sample is 42.7.15, which fixes CVE-2026-54291,
  CVE-2026-134841 .. CVE-2026-134848 and CVE-2026-107314/107315.

### Added

- Optional `pre-load-sql` and `post-load-sql` target scripts, executed in a target transaction.
- Case-insensitive source-to-target table and column mapping.
- Optional parallel key-range loading with per-range resume and throttled progress reporting.
- Identity/sequence position validation controlled by `validate-sequences`.
- Optional `VACUUM (ANALYZE)` after the validation phase.
- Soft SCN capture fallback from `DBMS_FLASHBACK` to `V$DATABASE`, controlled by
  `source-guard.require-scn`.
- Prefix wildcard support in `exclude-tables`.
- Optional `failure-sql` compensation hook for failures after a successful pre-load script.
- Optional `range-load-timeout-seconds` bound for normal range loading; `0` means no limit.
- Runnable `samples/demo-app` end-to-end demo: Docker scripts for Oracle XE and PostgreSQL, seed
  data, a one-shot migration and the expected output.

### Changed

- **Breaking:** requires Spring Boot 4.2.x. `DataSourceAutoConfiguration`/`DataSourceBuilder` moved
  to `spring-boot-jdbc`, and the Actuator health API moved to
  `org.springframework.boot.health.contributor` in `spring-boot-health`; the starter follows the new
  packages and modules.
- The published POM no longer imports `spring-boot-dependencies`. Its four API dependencies carry
  explicit versions, so the starter does not constrain the consumer's whole Spring Boot graph.
- Testcontainers updated to 2.0.5 (the 2.x artifact names are `testcontainers-*`).
- Compatibility matrix corrected: 0.2.x targets Boot 4.2.x; 0.1.x is the legacy Boot 3.5 line and
  has no public OSS security fixes for Spring 6.2.
- Cyclic target foreign keys are accepted when a pre-load SQL script is configured.
- Every `COPY`/batch write verifies that the reported row count matches the chunk size.

### Fixed

- Maven Central validation now accepts the POM: optional dependencies (`ojdbc11`, `postgresql`,
  `spring-boot-health`, `micrometer-core`) publish explicit versions instead of relying on the
  removed Spring Boot BOM.
- Source-only columns no longer fail the whole job; they are skipped unless an explicit
  `column-mapping` points to a missing target column.
- Two source columns mapping to the same target column are rejected with a clear error.
- Pre-load SQL now runs after target-state validation, and truncation runs after pre-load SQL.
- Parallel range loading waits for all workers to stop before returning or propagating an error.
- Sequence values are resolved through `pg_get_serial_sequence` for serial and identity columns,
  including targets in a schema outside `search_path`.
- Empty plan lists report the configured `validate-after-load` value instead of always `true`.
- Pool validation uses `range-parallelism <= source.max-pool-size` and
  `range-parallelism + 1 <= target.max-pool-size`.
- Vacuum runs after the validation phase, and an unsupported writer produces a clear configuration
  error.
- When range workers do not stop within `shutdown-timeout-seconds`, the advisory lock is retained
  until the JVM exits instead of allowing a concurrent migration.
- Normal range loading is no longer limited by `shutdown-timeout-seconds`; a slow but progressing
  load can finish, while `range-load-timeout-seconds` can optionally bound it.
- `failure-sql` compensation is skipped when range workers did not stop in time.
- Vacuum inside an active transaction now fails with a clear configuration error.
- `column-mapping` entries that reference unknown source columns now fail fast, and mapping entries
  for unknown source tables log a warning.
- Sequence validation now checks every identity/sequence column, not only the keyset column.
- `TIMESTAMP WITH TIME ZONE` values are normalized to an instant, so validation no longer depends on
  the JDBC session time zone.
- `CHAR`/`NCHAR` validation ignores Oracle padding, and `RAW` length comparison counts bytes instead
  of the hexadecimal representation.
- `INTERVAL DAY TO SECOND` and `INTERVAL YEAR TO MONTH` are normalized for checksum comparison.
- Target checksums stream rows in a read-only transaction with the configured fetch size instead of
  loading the whole table into memory.
- Parallel range loading materializes CLOB/BLOB values while the source result set is still open, so
  they remain valid after the source connection is returned to the pool.
- `XMLTYPE`, `TIMESTAMP WITH LOCAL TIME ZONE` and Oracle ARRAY/object columns now fail during planning
  with an actionable message instead of failing partway through a load.

## [0.1.0] - 2026-12-03

### Added

- Initial Barge Spring Boot Starter release.
- Oracle-to-PostgreSQL initial-load migration with chunked reads and `COPY`.
- Streaming CLOB/BLOB handling without materializing LOBs in memory.
- Aggregate validation and full-table SHA-256 multiset checksums.
- Oracle source idle/SCN guard.
- Durable audit table with versioned schema upgrades.
- Optional Micrometer metrics, Actuator health, source-guard, retry and one-shot mode.
- Spring Boot 3.5.x / Java 17 support.

[1.0.0]: https://github.com/baileyseye/barge-spring-boot-starter/compare/v0.4.0...HEAD
[0.5.0]: https://github.com/baileyseye/barge-spring-boot-starter/compare/v0.4.0...HEAD
[0.4.0]: https://github.com/baileyseye/barge-spring-boot-starter/releases/tag/v0.4.0
[0.3.2]: https://github.com/baileyseye/barge-spring-boot-starter/releases/tag/v0.3.2
[0.3.1]: https://github.com/baileyseye/barge-spring-boot-starter/releases/tag/v0.3.1
[0.3.0]: https://github.com/baileyseye/barge-spring-boot-starter/releases/tag/v0.3.0
[0.2.0]: https://github.com/baileyseye/barge-spring-boot-starter/releases/tag/v0.2.0
[0.1.0]: https://github.com/baileyseye/barge-spring-boot-starter/releases/tag/v0.1.0
