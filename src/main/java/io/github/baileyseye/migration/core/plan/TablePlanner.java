package io.github.baileyseye.migration.core.plan;

import io.github.baileyseye.migration.config.BargeMigrationProperties;
import io.github.baileyseye.migration.core.exception.MigrationException;
import io.github.baileyseye.migration.core.metadata.MetadataProvider;
import io.github.baileyseye.migration.core.model.ColumnMetadata;
import io.github.baileyseye.migration.core.model.ColumnPlan;
import io.github.baileyseye.migration.core.model.PrimaryKeyMetadata;
import io.github.baileyseye.migration.core.model.TablePlan;
import io.github.baileyseye.migration.core.writer.TargetWriter;
import java.math.BigDecimal;
import java.sql.Types;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Builds table plans from source metadata and verifies them against the target schema.
 *
 * <p>Columns are matched case-insensitively unless an explicit column mapping is configured.
 * Target-only columns are allowed when they are nullable, have a default or are identity columns.
 * Tables are ordered by their target foreign keys so that parents are loaded first. A cyclic
 * foreign-key graph between different tables is accepted only when a pre-load SQL script is
 * configured, because that script is expected to drop the constraints. A self-reference is logged
 * and ignored for ordering: it does not change the order of tables, although a forward reference
 * can still fail while the table is loaded in primary-key order.
 */
public class TablePlanner {

  private static final Logger log = LoggerFactory.getLogger(TablePlanner.class);
  private static final Set<Integer> INTEGER_KEY_TYPES = Set.of(
    Types.TINYINT, Types.SMALLINT, Types.INTEGER, Types.BIGINT, Types.NUMERIC, Types.DECIMAL);
  private static final Set<String> SYSTEM_TABLES = Set.of(
    "databasechangelog", "databasechangeloglock", "migration_job", "migration_job_schema");

  private final MetadataProvider metadataProvider;
  private final TargetWriter targetWriter;
  private final BargeMigrationProperties properties;

  public TablePlanner(
    MetadataProvider metadataProvider,
    TargetWriter targetWriter,
    BargeMigrationProperties properties) {
    this.metadataProvider = metadataProvider;
    this.targetWriter = targetWriter;
    this.properties = properties;
  }

  /** Builds plans for all eligible tables, optionally restricted to one source or target table. */
  public List<TablePlan> buildPlans(String requestedTable) {
    Set<String> include = lowerSet(properties.getIncludeTables());
    List<String> excludePatterns = lowerPatterns(properties.getExcludeTables());
    String requested = requestedTable == null || requestedTable.isBlank()
      ? null
      : requestedTable.trim().toLowerCase(Locale.ROOT);

    Map<String, String> targetTablesByName = new LinkedHashMap<>();

    for (String targetTable : targetWriter.listTables()) {
      targetTablesByName.put(targetTable.toLowerCase(Locale.ROOT), targetTable);
    }

    List<String> sourceTables = metadataProvider.listTables();
    warnAboutUnknownTableMappings(sourceTables);

    Map<String, TablePlan> plansByTarget = new LinkedHashMap<>();

    for (String sourceTable : sourceTables) {
      String sourceLower = sourceTable.toLowerCase(Locale.ROOT);
      String resolvedTarget = resolveTargetTable(sourceTable);

      if (requested != null) {
        if (!sourceLower.equals(requested) && !resolvedTarget.equals(requested)) {
          continue;
        }
      } else if (!include.isEmpty() && !include.contains(sourceLower)) {
        continue;
      }

      if (isSystemTable(sourceLower) || isExcluded(sourceLower, excludePatterns)) {
        continue;
      }

      String targetTable = targetTablesByName.get(resolvedTarget);

      if (targetTable == null) {
        if (requested != null || include.contains(sourceLower)) {
          throw new MigrationException("Target table '" + resolvedTarget
            + "' for source table '" + sourceTable + "' does not exist");
        }

        log.debug("Skipping source table '{}': no target table named '{}'",
          sourceTable, resolvedTarget);
        continue;
      }

      String targetKey = targetTable.toLowerCase(Locale.ROOT);
      TablePlan existing = plansByTarget.get(targetKey);

      if (existing != null) {
        throw new MigrationException("Source tables '" + existing.sourceTable() + "' and '"
          + sourceTable + "' both map to target table '" + targetTable + "'");
      }

      plansByTarget.put(targetKey, buildPlan(sourceTable, targetTable));
    }

    if (requested != null && plansByTarget.isEmpty()) {
      throw new MigrationException("Requested table '" + requestedTable
        + "' was not found in the source or target");
    }

    List<TablePlan> ordered = orderByForeignKeys(plansByTarget);
    log.info("Migration plans: {}", ordered.stream().map(TablePlan::targetTable).toList());

    return ordered;
  }

  private TablePlan buildPlan(String sourceTable, String targetTable) {
    List<ColumnMetadata> sourceColumns = metadataProvider.listColumns(sourceTable);
    List<ColumnMetadata> targetColumns = targetWriter.listColumns(targetTable);
    Map<String, ColumnMetadata> sourceByName = byLowerName(sourceColumns);
    Map<String, ColumnMetadata> targetByName = byLowerName(targetColumns);
    Map<String, String> configuredColumns = resolveColumnMapping(sourceTable);
    warnAboutUnknownColumnMappings(sourceTable, configuredColumns, sourceByName);
    Map<String, String> targetToSource = new LinkedHashMap<>();
    Map<String, String> sourceToTarget = new LinkedHashMap<>();

    for (ColumnMetadata sourceColumn : sourceColumns) {
      String mappedTarget = explicitTarget(configuredColumns, sourceColumn.name());
      String targetName = mappedTarget == null ? sourceColumn.name() : mappedTarget;
      String targetLower = targetName.toLowerCase(Locale.ROOT);

      if (!targetByName.containsKey(targetLower)) {
        if (mappedTarget == null) {
          log.debug("Skipping source column '{}.{}': no writable target column '{}' exists",
            sourceTable, sourceColumn.name(), targetName);
          continue;
        }

        throw new MigrationException("Mapped target column '" + targetTable + "." + targetName
          + "' for source column '" + sourceTable + "." + sourceColumn.name()
          + "' does not exist or is not writable (for example, a generated column)");
      }

      rejectUnsupportedColumn(sourceTable, sourceColumn);
      String existingSource = targetToSource.get(targetLower);

      if (existingSource != null) {
        throw new MigrationException("Source columns '" + sourceTable + "." + existingSource
          + "' and '" + sourceTable + "." + sourceColumn.name()
          + "' both map to target column '" + targetTable + "." + targetName + "'");
      }

      targetToSource.put(targetLower, sourceColumn.name());
      sourceToTarget.put(sourceColumn.name().toLowerCase(Locale.ROOT), targetName);
    }

    List<ColumnPlan> columns = new ArrayList<>();

    boolean checksumJson = false;

    for (ColumnMetadata targetColumn : targetColumns) {
      String targetLower = targetColumn.name().toLowerCase(Locale.ROOT);
      String sourceName = targetToSource.get(targetLower);

      if (sourceName == null) {
        if (!targetColumn.nullable() && !targetColumn.hasDefault() && !targetColumn.autoIncrement()) {
          throw new MigrationException("Target column '" + targetTable + "." + targetColumn.name()
            + "' is required but missing in source table '" + sourceTable + "'");
        }

        continue;
      }

      ColumnMetadata sourceColumn = sourceByName.get(sourceName.toLowerCase(Locale.ROOT));

      if (sourceColumn != null) {
        rejectUnsupportedTargetColumn(targetTable, targetColumn);
        checksumJson = checksumJson
          || (properties.isValidateAfterLoad() && properties.isValidateChecksums()
            && isJsonColumn(targetColumn));
        columns.add(new ColumnPlan(sourceColumn.name(), targetColumn.name(),
          targetColumn.typeName()));
      }
    }

    if (checksumJson) {
      log.warn("Table '{}' has a json/jsonb target column; checksum validation compares text "
        + "values and jsonb canonicalizes whitespace and key order, so a valid load can still "
        + "report a mismatch. Disable validate-checksums or provide a canonicalizing validator.",
        targetTable);
    }

    Optional<PrimaryKeyMetadata> primaryKey = metadataProvider.primaryKey(sourceTable);
    String sourceKey = null;
    String targetKey = null;

    if (primaryKey.isPresent() && primaryKey.get().singleColumn()) {
      String candidate = primaryKey.get().columns().get(0);
      ColumnMetadata sourceKeyMetadata = sourceByName.get(candidate.toLowerCase(Locale.ROOT));
      String targetCandidate = sourceToTarget.get(candidate.toLowerCase(Locale.ROOT));
      ColumnMetadata targetKeyMetadata = targetCandidate == null
        ? null
        : targetByName.get(targetCandidate.toLowerCase(Locale.ROOT));

      if (sourceKeyMetadata != null && targetKeyMetadata == null) {
        if (isIntegerKey(sourceKeyMetadata)) {
          throw new MigrationException("Source primary key column '" + sourceTable + "."
            + sourceKeyMetadata.name() + "' has no target column; configure column-mapping");
        }

        log.warn("Source primary key column '{}.{}' is not integer and has no target column; "
          + "keyset pagination stays disabled", sourceTable, sourceKeyMetadata.name());
      }

      if (sourceKeyMetadata != null && targetKeyMetadata != null) {
        if (!isIntegerKey(sourceKeyMetadata) || !isIntegerKey(targetKeyMetadata)) {
          log.warn("Primary key '{}.{}' is not an integer key (source type {}, target type {}); "
            + "keyset pagination, range parallelism and resume stay disabled for table '{}'",
            sourceTable, sourceKeyMetadata.name(), sourceKeyMetadata.typeName(),
            targetKeyMetadata.typeName(), sourceTable);
        } else {
          if (exceedsLongRange(sourceKeyMetadata, sourceTable)) {
            throw new MigrationException("Primary key '" + sourceTable + "."
              + sourceKeyMetadata.name() + "' has non-integral values or exceeds the 64-bit range "
              + "supported by keyset pagination; use a narrower integer key or a custom reader");
          }

          sourceKey = sourceKeyMetadata.name();
          targetKey = targetKeyMetadata.name();
        }
      }
    }

    if (columns.isEmpty()) {
      throw new MigrationException("No common columns between source '" + sourceTable
        + "' and target '" + targetTable + "'");
    }

    return new TablePlan(sourceTable, targetTable, columns, sourceKey, targetKey);
  }

  private List<TablePlan> orderByForeignKeys(Map<String, TablePlan> plansByTarget) {
    Map<String, Set<String>> dependencies = new HashMap<>();

    for (TablePlan plan : plansByTarget.values()) {
      Set<String> parents = new LinkedHashSet<>();
      String table = plan.targetTable().toLowerCase(Locale.ROOT);

      for (String referenced : targetWriter.referencedTables(plan.targetTable())) {
        String parent = referenced.toLowerCase(Locale.ROOT);

        if (parent.equals(table)) {
          log.warn("Target table '{}' has a self-referencing foreign key; the edge is ignored "
            + "for table ordering. Rows are loaded in the reader's order (primary-key order for "
            + "keyset loads), so a forward reference can still fail; use pre-load-sql to drop or "
            + "defer the constraint.", plan.targetTable());
        } else if (plansByTarget.containsKey(parent)) {
          parents.add(parent);
        }
      }

      dependencies.put(table, parents);
    }

    List<TablePlan> ordered = new ArrayList<>();
    Set<String> visiting = new HashSet<>();
    Set<String> visited = new HashSet<>();

    for (String table : plansByTarget.keySet()) {
      visit(table, plansByTarget, dependencies, visiting, visited, ordered);
    }

    if (ordered.size() != plansByTarget.size()) {
      throw new MigrationException("Unable to determine a foreign-key-safe order for tables "
        + plansByTarget.values().stream().map(TablePlan::targetTable).toList());
    }

    return ordered;
  }

  private void visit(
    String table,
    Map<String, TablePlan> plans,
    Map<String, Set<String>> dependencies,
    Set<String> visiting,
    Set<String> visited,
    List<TablePlan> ordered) {
    if (visited.contains(table)) {
      return;
    }

    if (!visiting.add(table)) {
      if (properties.getPreLoadSql() == null || properties.getPreLoadSql().isBlank()) {
        throw new MigrationException("Cyclic foreign keys around target table '" + table
          + "'. Configure barge.migration.pre-load-sql to drop the foreign keys before loading.");
      }

      log.warn("Cyclic foreign keys around target table {}; pre-load SQL is configured, "
        + "keeping a deterministic order", table);

      return;
    }

    for (String parent : dependencies.getOrDefault(table, Set.of())) {
      visit(parent, plans, dependencies, visiting, visited, ordered);
    }

    visiting.remove(table);
    visited.add(table);
    ordered.add(plans.get(table));
  }

  private String resolveTargetTable(String sourceTable) {
    for (Map.Entry<String, String> entry : properties.getTableMapping().entrySet()) {
      if (entry.getKey() != null && entry.getKey().equalsIgnoreCase(sourceTable)) {
        String target = entry.getValue();

        if (target == null || target.isBlank()) {
          throw new MigrationException("Table mapping for '" + sourceTable
            + "' points to an empty target table name");
        }

        return target.trim().toLowerCase(Locale.ROOT);
      }
    }

    return sourceTable.toLowerCase(Locale.ROOT);
  }

  private void warnAboutUnknownTableMappings(List<String> sourceTables) {
    for (String mappedSource : properties.getTableMapping().keySet()) {
      if (isUnknownSourceTable(mappedSource, sourceTables)) {
        log.warn("table-mapping entry '{}' does not match any source table", mappedSource);
      }
    }

    for (String mappedSource : properties.getColumnMapping().keySet()) {
      if (isUnknownSourceTable(mappedSource, sourceTables)) {
        log.warn("column-mapping entry '{}' does not match any source table", mappedSource);
      }
    }
  }

  private boolean isUnknownSourceTable(String candidate, List<String> sourceTables) {
    if (candidate == null || candidate.isBlank()) {
      return false;
    }

    return sourceTables.stream().noneMatch(table -> table.equalsIgnoreCase(candidate.trim()));
  }

  private void warnAboutUnknownColumnMappings(
    String sourceTable,
    Map<String, String> configuredColumns,
    Map<String, ColumnMetadata> sourceByName) {
    for (String configuredColumn : configuredColumns.keySet()) {
      if (configuredColumn == null || configuredColumn.isBlank()) {
        continue;
      }

      if (!sourceByName.containsKey(configuredColumn.trim().toLowerCase(Locale.ROOT))) {
        throw new MigrationException("column-mapping for source table '" + sourceTable
          + "' references unknown source column '" + configuredColumn + "'");
      }
    }
  }

  private Map<String, String> resolveColumnMapping(String sourceTable) {
    for (Map.Entry<String, Map<String, String>> entry : properties.getColumnMapping().entrySet()) {
      if (entry.getKey() != null && entry.getKey().equalsIgnoreCase(sourceTable)
        && entry.getValue() != null) {
        return entry.getValue();
      }
    }

    return Map.of();
  }

  private String explicitTarget(Map<String, String> configuredColumns, String sourceColumn) {
    for (Map.Entry<String, String> entry : configuredColumns.entrySet()) {
      if (entry.getKey() != null && entry.getKey().equalsIgnoreCase(sourceColumn)) {
        String target = entry.getValue();

        if (target == null || target.isBlank()) {
          throw new MigrationException("Column mapping for '" + sourceColumn
            + "' points to an empty target column name");
        }

        return target.trim();
      }
    }

    return null;
  }

  private void rejectUnsupportedTargetColumn(String targetTable, ColumnMetadata column) {
    String typeName = column.typeName() == null
      ? ""
      : column.typeName().trim().toLowerCase(Locale.ROOT);

    if (typeName.equals("bit") || typeName.startsWith("bit(") || typeName.equals("varbit")
      || typeName.startsWith("bit varying")) {
      throw new MigrationException("Target column '" + targetTable + "." + column.name()
        + "' is PostgreSQL " + column.typeName() + ", which the built-in writer and validators "
        + "do not support. Map it to a boolean, text or numeric target column, or provide a "
        + "custom TablePlanner and validators.");
    }
  }

  private boolean isJsonColumn(ColumnMetadata column) {
    String typeName = column.typeName() == null
      ? ""
      : column.typeName().trim().toLowerCase(Locale.ROOT);

    return typeName.equals("json") || typeName.equals("jsonb");
  }

  private void rejectUnsupportedColumn(String sourceTable, ColumnMetadata column) {
    String typeName = column.typeName() == null
      ? ""
      : column.typeName().toUpperCase(Locale.ROOT);

    if (typeName.contains("XMLTYPE")) {
      throw new MigrationException("Source column '" + sourceTable + "." + column.name()
        + "' is XMLTYPE, which the built-in reader does not support without Oracle XDB. "
        + "Exclude the column or provide a custom TablePlanner and RowReader for it.");
    }

    if (typeName.contains("BFILE")) {
      throw new MigrationException("Source column '" + sourceTable + "." + column.name()
        + "' is BFILE, an external LOB that the built-in reader cannot materialize. "
        + "Exclude the column or provide a custom RowReader for it.");
    }

    if (typeName.equals("LONG") || typeName.equals("LONG RAW")) {
      throw new MigrationException("Source column '" + sourceTable + "." + column.name()
        + "' is Oracle " + column.typeName() + ", which the built-in aggregate validation cannot "
        + "query. Exclude the column or expose it as CLOB/BLOB through a view or a custom reader.");
    }

    if (typeName.contains("LOCAL TIME ZONE")) {
      throw new MigrationException("Source column '" + sourceTable + "." + column.name()
        + "' is TIMESTAMP WITH LOCAL TIME ZONE, which is not supported by the built-in "
        + "timestamp mapping; use a column mapping to a compatible target or a custom RowReader.");
    }

    if (column.jdbcType() == Types.ARRAY || column.jdbcType() == Types.STRUCT
      || column.jdbcType() == Types.REF) {
      throw new MigrationException("Source column '" + sourceTable + "." + column.name()
        + "' is an Oracle ARRAY, object or REF type, which is not supported by the built-in "
        + "reader; exclude the column or use a custom RowReader.");
    }
  }

  private boolean isExcluded(String sourceLower, List<String> patterns) {
    for (String pattern : patterns) {
      if (matches(pattern, sourceLower)) {
        return true;
      }
    }

    return false;
  }

  /** Supports exact names and a trailing {@code *} prefix pattern, case-insensitively. */
  private boolean matches(String pattern, String value) {
    if (pattern.endsWith("*")) {
      String prefix = pattern.substring(0, pattern.length() - 1);

      return value.regionMatches(true, 0, prefix, 0, prefix.length());
    }

    return value.equalsIgnoreCase(pattern);
  }

  private Map<String, ColumnMetadata> byLowerName(List<ColumnMetadata> columns) {
    Map<String, ColumnMetadata> result = new LinkedHashMap<>();

    for (ColumnMetadata column : columns) {
      result.put(column.name().toLowerCase(Locale.ROOT), column);
    }

    return result;
  }

  private Set<String> lowerSet(List<String> values) {
    Set<String> result = new LinkedHashSet<>();

    for (String value : values) {
      if (value != null && !value.isBlank()) {
        result.add(value.trim().toLowerCase(Locale.ROOT));
      }
    }

    return result;
  }

  private List<String> lowerPatterns(List<String> values) {
    List<String> result = new ArrayList<>();

    for (String value : values) {
      if (value != null && !value.isBlank()) {
        result.add(value.trim().toLowerCase(Locale.ROOT));
      }
    }

    return result;
  }

  private boolean isIntegerKey(ColumnMetadata column) {
    if (!INTEGER_KEY_TYPES.contains(column.jdbcType())) {
      return false;
    }

    if (column.jdbcType() == Types.NUMERIC || column.jdbcType() == Types.DECIMAL) {
      // Oracle reports an unknown scale (a negative value such as -127) and size 0 for an
      // unconstrained NUMBER. The actual MIN/MAX are checked by exceedsLongRange before use.
      return column.decimalDigits() <= 0 || column.size() == 0;
    }

    return true;
  }

  private boolean isSystemTable(String table) {
    if (SYSTEM_TABLES.contains(table)) {
      return true;
    }

    String auditTable = properties.getAudit().getTableName().trim().toLowerCase(Locale.ROOT);

    return table.equals(auditTable) || table.equals(auditTable + "_schema");
  }

  private boolean exceedsLongRange(ColumnMetadata column, String table) {
    if (column.jdbcType() != Types.NUMERIC && column.jdbcType() != Types.DECIMAL) {
      return false;
    }

    int precision = column.size();
    int scale = column.decimalDigits();
    int effectivePrecision = precision <= 0 ? 0 : precision - Math.min(scale, 0);

    if (effectivePrecision > 0 && effectivePrecision <= 18) {
      return false;
    }

    Optional<MetadataProvider.NumericRange> range =
      metadataProvider.numericRange(table, column.name());

    if (range.isEmpty()) {
      return true;
    }

    MetadataProvider.NumericRange values = range.get();

    if (values.minimum() == null && values.maximum() == null) {
      return false;
    }

    if (values.minimum() == null || values.maximum() == null) {
      return true;
    }

    return !isIntegral(values.minimum())
      || !isIntegral(values.maximum())
      || isOutsideLong(values.minimum())
      || isOutsideLong(values.maximum());
  }

  private boolean isIntegral(BigDecimal value) {
    return value.stripTrailingZeros().scale() <= 0;
  }

  private boolean isOutsideLong(BigDecimal value) {
    return value.compareTo(BigDecimal.valueOf(Long.MIN_VALUE)) < 0
      || value.compareTo(BigDecimal.valueOf(Long.MAX_VALUE)) > 0;
  }
}
