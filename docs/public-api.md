# Public API and compatibility policy

The `io.github.baileyseye.migration` packages form the public API of the starter. A class is public
API when it is `public` in the main jar: the entry point (`MigrationRunner`), report/snapshot
records, configuration properties, exceptions, replaceable beans and SPI types such as
`MetadataProvider`, `RowReader`, `RangeRowReader`, `TargetWriter`, `MigrationValidator` and
`TablePlanner`. `TablePlan`, `ColumnPlan` and `ColumnMetadata` are public contract types because
`TargetWriter` and `MigrationValidator` receive them.

## Stability guarantees in 1.x

- Existing public type names, constructors, method signatures, record components, enum constants and
  thrown checked exceptions are kept in 1.x. Binary/source compatibility is checked by
  `PublicApiCompatibilityTest` against `src/test/resources/api/public-api-baseline.txt`.
- New public methods and types may be added in minor releases. New methods on SPI interfaces must be
  `default` methods; otherwise a breaking change is required.
- Existing configuration property names and their defaults are frozen in 1.x. New properties are
  additive. Behavior changes that require a property default change ship in a major release.
- Deprecations are announced in Javadoc (`@Deprecated(since = "...")`) and `CHANGELOG.md` for at least
  one minor release before removal in a major release.
- Internal implementation details may change without notice, but the public reflection baseline
  currently covers every public class in the main jar.

## Null, Optional and thread-safety contract

- Method parameters are required to be non-null unless Javadoc explicitly marks them nullable.
- Collections and reports returned by the starter are non-null and immutable; optional scalar lookup
  results use `Optional`/`OptionalLong` instead of nullable `Long` keys.
- Core beans (`MigrationRunner`, `MigrationEngine`, `PostgresTargetWriter`, `OracleRowReader`,
  `MigrationAuditRepository`) are designed to be shared between threads. Custom SPI implementations
  must be safe for concurrent use when `table-parallelism` or `range-parallelism` is greater than 1.
- `TargetWriter.countKeysBetween`, `maxKeyBetween` and `maxKey` return `OptionalLong.empty()` when
  no rows are present; `null` is never a valid return value.

## Compatibility verification

The `consumer-smoke` CI job publishes the starter to the local Maven repository and builds a minimal
consumer project against that published artifact (not the source tree). The integration job runs
against the documented PostgreSQL matrix.
