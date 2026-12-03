# Changelog

All notable changes to this project are documented here. The format follows
[Keep a Changelog](https://keepachangelog.com/en/1.1.0/), and the project uses
[Semantic Versioning](https://semver.org/).

## [Unreleased]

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

### Changed

- Cyclic target foreign keys are accepted when a pre-load SQL script is configured.
- Every `COPY`/batch write verifies that the reported row count matches the chunk size.

### Fixed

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

[0.1.0]: https://github.com/baileyseye/barge-spring-boot-starter/releases/tag/v0.1.0
