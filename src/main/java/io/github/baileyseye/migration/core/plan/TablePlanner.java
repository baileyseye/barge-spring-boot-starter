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
  private static final Set<String> SUPPORTED_SOURCE_TYPES = Set.of(
    "NUMBER", "NUMERIC", "DECIMAL", "INTEGER", "SMALLINT", "FLOAT", "REAL", "BINARY_FLOAT",
    "BINARY_DOUBLE", "DOUBLE PRECISION", "VARCHAR2", "NVARCHAR2", "VARCHAR", "NVARCHAR", "CHAR",
    "NCHAR", "CLOB", "NCLOB", "BLOB", "RAW", "DATE", "TIMESTAMP", "TIMESTAMP WITH TIME ZONE",
    "INTERVAL DAY TO SECOND", "INTERVAL YEAR TO MONTH", "BOOLEAN", "ROWID");
  private static final Set<Integer> SUPPORTED_JDBC_TYPES = Set.of(
    Types.NUMERIC, Types.DECIMAL, Types.TINYINT, Types.SMALLINT, Types.INTEGER, Types.BIGINT,
    Types.FLOAT, Types.REAL, Types.DOUBLE, Types.CHAR, Types.VARCHAR, Types.LONGVARCHAR,
    Types.NCHAR, Types.NVARCHAR, Types.LONGNVARCHAR, Types.CLOB, Types.NCLOB, Types.BINARY,
    Types.VARBINARY, Types.LONGVARBINARY, Types.BLOB, Types.DATE, Types.TIME,
    Types.TIME_WITH_TIMEZONE, Types.TIMESTAMP, Types.TIMESTAMP_WITH_TIMEZONE, Types.BOOLEAN,
    Types.ROWID);

  private final MetadataProvider metadataProvider;
  private final TargetWriter targetWriter;
  private final BargeMigrationProperties properties;
  private final ThreadLocal<List<String>> planningNotes =
    ThreadLocal.withInitial(ArrayList::new);

  public TablePlanner(
    MetadataProvider metadataProvider,
    TargetWriter targetWriter,
    BargeMigrationProperties properties) {
    this.metadataProvider = metadataProvider;
    this.targetWriter = targetWriter;
    this.properties = properties;
  }

  /**
   * Returns warnings collected by the latest {@link #buildPlans(String)} or
   * {@link #buildPlanBatches(String)} call on this thread and clears them. Used for the audit
   * skipped-objects summary.
   *
   * @since 1.0.0
   */
  public List<String> drainPlanningNotes() {
    List<String> notes = planningNotes.get();
    planningNotes.remove();

    return List.copyOf(notes);
  }

  private void addPlanningNote(String note) {
    planningNotes.get().add(note);
  }

  /** Builds plans for all eligible tables, optionally restricted to one source or target table. */
  public List<TablePlan> buildPlans(String requestedTable) {
    planningNotes.set(new ArrayList<>());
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
    Set<String> sourceTableNames = new LinkedHashSet<>();

    for (String sourceTable : sourceTables) {
      sourceTableNames.add(sourceTable.toLowerCase(Locale.ROOT));
    }

    for (String included : include) {
      if (!sourceTableNames.contains(included)) {
        throw new MigrationException("include-tables entry '" + included
          + "' does not match any source table");
      }
    }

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
        String message = "Target table '" + resolvedTarget + "' for source table '"
          + sourceTable + "' does not exist. Create it, map it with table-mapping, "
          + "exclude the source table, or set fail-on-missing-target-table=false";

        if (requested != null || include.contains(sourceLower)
          || properties.isFailOnMissingTargetTable()) {
          throw new MigrationException(message);
        }

        log.warn(message);
        addPlanningNote("table " + sourceTable + " -> target table " + resolvedTarget
          + " does not exist; skipped");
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

  /**
   * Groups plans into batches that can be loaded concurrently: tables inside one batch have no
   * foreign-key dependency on each other, and every parent batch precedes its children. When the
   * graph has a cycle (allowed only with pre-load SQL) the method falls back to singleton batches
   * so the deterministic order from {@link #buildPlans(String)} is preserved.
   *
   * @since 1.0.0
   */
  public List<List<TablePlan>> buildPlanBatches(String requestedTable) {
    List<TablePlan> ordered = buildPlans(requestedTable);

    if (ordered.size() <= 1) {
      return ordered.isEmpty() ? List.of() : List.of(ordered);
    }

    Map<String, TablePlan> byTarget = new LinkedHashMap<>();

    for (TablePlan plan : ordered) {
      byTarget.put(plan.targetTable().toLowerCase(Locale.ROOT), plan);
    }

    Map<String, Set<String>> dependencies = new LinkedHashMap<>();

    for (TablePlan plan : ordered) {
      String table = plan.targetTable().toLowerCase(Locale.ROOT);
      Set<String> parents = new LinkedHashSet<>();

      for (String referenced : targetWriter.referencedTables(plan.targetTable())) {
        String parent = referenced.toLowerCase(Locale.ROOT);

        if (!parent.equals(table) && byTarget.containsKey(parent)) {
          parents.add(parent);
        }
      }

      dependencies.put(table, parents);
    }

    Map<String, Integer> levels = new LinkedHashMap<>();
    Set<String> visiting = new HashSet<>();
    boolean[] cycle = {false};

    for (String table : dependencies.keySet()) {
      levelOf(table, dependencies, levels, visiting, cycle);
    }

    if (cycle[0]) {
      return ordered.stream().map(List::of).toList();
    }

    Map<Integer, List<TablePlan>> batches = new LinkedHashMap<>();

    for (TablePlan plan : ordered) {
      Integer level = levels.getOrDefault(plan.targetTable().toLowerCase(Locale.ROOT), 0);
      batches.computeIfAbsent(level, ignored -> new ArrayList<>()).add(plan);
    }

    return List.copyOf(batches.values());
  }

  private int levelOf(
    String table,
    Map<String, Set<String>> dependencies,
    Map<String, Integer> levels,
    Set<String> visiting,
    boolean[] cycle) {
    Integer existing = levels.get(table);

    if (existing != null) {
      return existing;
    }

    if (!visiting.add(table)) {
      cycle[0] = true;

      return 0;
    }

    int level = 0;

    for (String parent : dependencies.getOrDefault(table, Set.of())) {
      level = Math.max(level, levelOf(parent, dependencies, levels, visiting, cycle) + 1);
    }

    visiting.remove(table);
    levels.put(table, level);

    return level;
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
    List<String> missingTargetColumns = new ArrayList<>();

    for (ColumnMetadata sourceColumn : sourceColumns) {
      String mappedTarget = explicitTarget(configuredColumns, sourceColumn.name());
      String targetName = mappedTarget == null ? sourceColumn.name() : mappedTarget;
      String targetLower = targetName.toLowerCase(Locale.ROOT);

      if (!targetByName.containsKey(targetLower)) {
        if (mappedTarget != null) {
          throw new MigrationException("Mapped target column '" + targetTable + "." + targetName
            + "' for source column '" + sourceTable + "." + sourceColumn.name()
            + "' does not exist in the target table");
        }

        missingTargetColumns.add(sourceColumn.name());
        continue;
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
    List<ColumnPlan> validationOnlyColumns = new ArrayList<>();
    boolean checksumJson = false;

    for (ColumnMetadata targetColumn : targetColumns) {
      String targetLower = targetColumn.name().toLowerCase(Locale.ROOT);
      String sourceName = targetToSource.get(targetLower);

      if (sourceName == null) {
        if (targetColumn.generated()) {
          log.warn("Target generated column '{}.{}' has no source column; PostgreSQL computes "
            + "it and the built-in validation cannot compare it", targetTable, targetColumn.name());
          addPlanningNote("target generated column " + targetTable + "." + targetColumn.name()
            + " -> no source column; not validated");
          continue;
        }

        if (!targetColumn.nullable() && !targetColumn.hasDefault() && !targetColumn.autoIncrement()) {
          throw new MigrationException("Target column '" + targetTable + "." + targetColumn.name()
            + "' is required but missing in source table '" + sourceTable + "'");
        }

        String reason = targetColumn.autoIncrement() ? "generated identity values"
          : targetColumn.hasDefault() ? "the target default '" + targetColumn.defaultValue() + "'"
          : "NULL";
        String message = "Target column '" + targetTable + "." + targetColumn.name()
          + "' has no source column and will be filled with " + reason;

        if (properties.isFailOnUnmappedTargetColumn()) {
          throw new MigrationException(message
            + ". Map it with column-mapping or set fail-on-unmapped-target-column=false");
        }

        log.warn(message);
        addPlanningNote("target column " + targetTable + "." + targetColumn.name() + " -> "
          + reason + " (no source column)");
        continue;
      }

      ColumnMetadata sourceColumn = sourceByName.get(sourceName.toLowerCase(Locale.ROOT));

      if (sourceColumn != null) {
        rejectUnsupportedTargetColumn(targetTable, targetColumn);
        checksumJson = checksumJson
          || (properties.isValidateAfterLoad() && properties.isValidateChecksums()
            && isJsonColumn(targetColumn));
        ColumnPlan plannedColumn = new ColumnPlan(sourceColumn.name(), targetColumn.name(),
          targetColumn.typeName());

        if (targetColumn.generated()) {
          validationOnlyColumns.add(plannedColumn);
          log.info("Target generated column '{}.{}' will be validated against source '{}.{}' "
            + "without being written by COPY", targetTable, targetColumn.name(), sourceTable,
            sourceColumn.name());
        } else {
          columns.add(plannedColumn);
        }
      }
    }

    if (checksumJson) {
      log.info("Table '{}' has a json/jsonb target column; checksum validation canonicalizes JSON "
        + "values and aggregate statistics checks only non-null counts", targetTable);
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

      if (targetKeyMetadata != null && targetKeyMetadata.generated()) {
        throw new MigrationException("Target primary key column '" + targetTable + "."
          + targetKeyMetadata.name() + "' is generated and cannot receive migrated key values");
      }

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

    if (!missingTargetColumns.isEmpty()) {
      String missing = String.join(", ", missingTargetColumns);
      String message = "Source column(s) [" + missing + "] of table '" + sourceTable
        + "' have no target column in '" + targetTable + "'. Map them with column-mapping, "
        + "add them to the target table, or set fail-on-missing-target-column=false";

      if (properties.isFailOnMissingTargetColumn()) {
        throw new MigrationException(message);
      }

      for (String column : missingTargetColumns) {
        log.warn("Skipping source column '{}.{}': no target column in '{}' "
          + "(fail-on-missing-target-column=false)", sourceTable, column, targetTable);
        addPlanningNote("source column " + sourceTable + "." + column
          + " -> no target column; skipped");
      }
    }

    if (columns.isEmpty()) {
      throw new MigrationException("No common columns between source '" + sourceTable
        + "' and target '" + targetTable + "'");
    }

    List<ColumnPlan> allPlannedColumns = new ArrayList<>(columns);
    allPlannedColumns.addAll(validationOnlyColumns);

    for (ColumnPlan column : allPlannedColumns) {
      ColumnMetadata sourceColumn = sourceByName.get(column.sourceColumn().toLowerCase(Locale.ROOT));
      ColumnMetadata targetColumn = targetByName.get(column.targetColumn().toLowerCase(Locale.ROOT));

      if (sourceColumn != null && targetColumn != null) {
        validateTypeCompatibility(sourceTable, sourceColumn, targetTable, targetColumn);
      }
    }

    return new TablePlan(sourceTable, targetTable, columns, sourceKey, targetKey,
      validationOnlyColumns);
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

    if (typeName.isBlank()) {
      if (!SUPPORTED_JDBC_TYPES.contains(column.jdbcType())) {
        throw unsupportedType(sourceTable, column);
      }

      return;
    }

    String baseType = baseOracleType(typeName);

    if (!SUPPORTED_SOURCE_TYPES.contains(baseType)) {
      throw unsupportedType(sourceTable, column);
    }
  }

  private MigrationException unsupportedType(String sourceTable, ColumnMetadata column) {
    return new MigrationException("Source column '" + sourceTable + "." + column.name()
      + "' has unsupported Oracle type '" + column.typeName()
      + "'. Supported types: " + SUPPORTED_SOURCE_TYPES + ". Exclude the column, expose it "
      + "as a supported type through a view, or provide a custom RowReader.");
  }

  private String baseOracleType(String typeName) {
    return typeName.toUpperCase(Locale.ROOT)
      .replaceAll("\\([^)]*\\)", " ")
      .replaceAll("\\s+", " ")
      .trim();
  }

  private void validateTypeCompatibility(
    String sourceTable,
    ColumnMetadata source,
    String targetTable,
    ColumnMetadata target) {
    if (properties.isAllowLossyTypeMapping()) {
      return;
    }

    TypeFamily sourceFamily = sourceFamily(source);
    TypeFamily targetFamily = targetFamily(target);

    if (targetFamily == TypeFamily.OTHER) {
      log.warn("Target column '{}.{}' has unsigned/unknown PostgreSQL type '{}'; built-in "
        + "validation will only compare non-null counts for it",
        targetTable, target.name(), target.typeName());

      return;
    }

    if (sourceFamily == targetFamily) {
      if (sourceFamily == TypeFamily.EXACT_NUMERIC) {
        validateNumericCompatibility(sourceTable, source, targetTable, target);
      } else if (sourceFamily == TypeFamily.APPROX_NUMERIC) {
        validateApproxCompatibility(sourceTable, source, targetTable, target);
      } else if (sourceFamily == TypeFamily.TEXT) {
        validateTextCompatibility(sourceTable, source, targetTable, target);
      } else if (sourceFamily == TypeFamily.TIMESTAMP || sourceFamily == TypeFamily.TIMESTAMP_TZ) {
        validateTemporalCompatibility(sourceTable, source, targetTable, target);
      }

      return;
    }

    if (sourceFamily == TypeFamily.EXACT_NUMERIC && targetFamily == TypeFamily.BOOLEAN) {
      return;
    }

    if (sourceFamily == TypeFamily.APPROX_NUMERIC && targetFamily == TypeFamily.EXACT_NUMERIC) {
      return;
    }

    if (sourceFamily == TypeFamily.TEXT && targetFamily == TypeFamily.BOOLEAN) {
      return;
    }

    if (sourceFamily == TypeFamily.TEXT && targetFamily == TypeFamily.JSON) {
      return;
    }

    if (sourceFamily == TypeFamily.TEXT && (targetFamily == TypeFamily.EXACT_NUMERIC
      || targetFamily == TypeFamily.APPROX_NUMERIC || targetFamily == TypeFamily.BINARY
      || targetFamily == TypeFamily.DATE || targetFamily == TypeFamily.TIMESTAMP
      || targetFamily == TypeFamily.TIMESTAMP_TZ)) {
      log.info("Source column '{}.{}' ({}) is text and target '{}.{}' is {}; PostgreSQL will "
        + "parse values on load", sourceTable, source.name(), source.typeName(),
        targetTable, target.name(), target.typeName());

      return;
    }

    if (sourceFamily == TypeFamily.BINARY && targetFamily == TypeFamily.TEXT) {
      return;
    }

    if (isTemporalFamily(sourceFamily) && isTemporalFamily(targetFamily)) {
      validateTemporalCompatibility(sourceTable, source, targetTable, target);

      return;
    }

    throw new MigrationException("Unsupported type mapping for column '" + sourceTable + "."
      + source.name() + "' (" + source.typeName() + ") -> '" + targetTable + "."
      + target.name() + "' (" + target.typeName() + "); fix the target type or set "
      + "allow-lossy-type-mapping=true explicitly");
  }

  private void validateNumericCompatibility(
    String sourceTable,
    ColumnMetadata source,
    String targetTable,
    ColumnMetadata target) {
    String sourceType = normalizedTypeName(source);
    boolean knownSource = source.size() > 0 && source.decimalDigits() != -127
      && !sourceType.contains("FLOAT") && !sourceType.contains("DOUBLE");

    if (!knownSource) {
      log.warn("Precision/scale of source column '{}.{}' ({}) is not fully known; target "
        + "column '{}.{}' ({}) may overflow or round. Runtime validation will verify values",
        sourceTable, source.name(), source.typeName(), targetTable, target.name(),
        target.typeName());

      return;
    }

    int scale = source.decimalDigits();
    int integerDigits = source.size() - scale;
    int scaleDigits = Math.max(scale, 0);
    int targetType = target.jdbcType();

    if (targetType == Types.TINYINT || targetType == Types.SMALLINT || targetType == Types.INTEGER
      || targetType == Types.BIGINT) {
      int maxIntegerDigits = switch (targetType) {
        case Types.TINYINT -> 3;
        case Types.SMALLINT -> 5;
        case Types.INTEGER -> 10;
        default -> 19;
      };

      if (scaleDigits > 0) {
        throw narrowing(sourceTable, source, targetTable, target);
      }

      if (integerDigits > maxIntegerDigits) {
        throw narrowing(sourceTable, source, targetTable, target);
      }

      return;
    }

    if (targetType != Types.NUMERIC && targetType != Types.DECIMAL) {
      return;
    }

    int targetPrecision = target.size();

    if (targetPrecision <= 0) {
      return;
    }

    int targetScale = target.decimalDigits();

    if (targetScale < 0 || scaleDigits > targetScale) {
      throw narrowing(sourceTable, source, targetTable, target);
    }

    int targetIntegerDigits = targetPrecision - targetScale;

    if (integerDigits > targetIntegerDigits) {
      throw narrowing(sourceTable, source, targetTable, target);
    }
  }

  private MigrationException narrowing(
    String sourceTable,
    ColumnMetadata source,
    String targetTable,
    ColumnMetadata target) {
    return new MigrationException("Narrowing numeric mapping for column '" + sourceTable + "."
      + source.name() + "' (" + source.typeName() + "(" + source.size() + ","
      + source.decimalDigits() + ")) -> '" + targetTable + "." + target.name() + "' ("
      + target.typeName() + "). Fix the target type or set allow-lossy-type-mapping=true");
  }

  private void validateTextCompatibility(
    String sourceTable,
    ColumnMetadata source,
    String targetTable,
    ColumnMetadata target) {
    String targetType = normalizedTypeName(target);
    int targetSize = target.size();
    boolean targetUnbounded = targetType.equals("TEXT") || targetType.equals("CLOB")
      || targetSize <= 0 || targetSize >= 10_485_760;

    if (targetUnbounded) {
      return;
    }

    boolean sourceUnbounded = source.jdbcType() == Types.CLOB || source.jdbcType() == Types.NCLOB
      || source.jdbcType() == Types.LONGVARCHAR || source.jdbcType() == Types.LONGNVARCHAR
      || source.size() <= 0;

    if (sourceUnbounded || source.size() > targetSize) {
      throw new MigrationException("Narrowing character mapping for column '" + sourceTable + "."
        + source.name() + "' (" + source.typeName() + ", size " + source.size() + ") -> '"
        + targetTable + "." + target.name() + "' (" + target.typeName() + ", size "
        + target.size() + "). Fix the target type or set allow-lossy-type-mapping=true");
    }
  }

  private void validateApproxCompatibility(
    String sourceTable,
    ColumnMetadata source,
    String targetTable,
    ColumnMetadata target) {
    String sourceType = normalizedTypeName(source);
    String targetType = normalizedTypeName(target);
    boolean targetIsReal = targetType.equals("REAL") || targetType.startsWith("FLOAT4")
      || target.jdbcType() == Types.REAL;

    if (targetIsReal && !sourceType.contains("BINARY_FLOAT")) {
      throw new MigrationException("Lossy floating-point mapping for column '" + sourceTable + "."
        + source.name() + "' (" + source.typeName() + ") -> '" + targetTable + "."
        + target.name() + "' (" + target.typeName() + "); use double precision or numeric, "
        + "or set allow-lossy-type-mapping=true");
    }
  }

  private boolean isTemporalFamily(TypeFamily family) {
    return family == TypeFamily.DATE || family == TypeFamily.TIMESTAMP
      || family == TypeFamily.TIMESTAMP_TZ || family == TypeFamily.TIME;
  }

  private void validateTemporalCompatibility(
    String sourceTable,
    ColumnMetadata source,
    String targetTable,
    ColumnMetadata target) {
    TypeFamily sourceFamily = sourceFamily(source);
    TypeFamily targetFamily = targetFamily(target);

    if ((sourceFamily == TypeFamily.TIMESTAMP || sourceFamily == TypeFamily.TIMESTAMP_TZ
      || sourceFamily == TypeFamily.DATE) && targetFamily == TypeFamily.DATE) {
      log.warn("Source column '{}.{}' ({}) is mapped to PostgreSQL date '{}.{}'; time of day "
        + "will be truncated", sourceTable, source.name(), source.typeName(),
        targetTable, target.name());

      return;
    }

    if (sourceFamily == TypeFamily.DATE
      && (targetFamily == TypeFamily.TIMESTAMP || targetFamily == TypeFamily.TIMESTAMP_TZ)) {
      return;
    }

    if (sourceFamily == TypeFamily.TIMESTAMP && targetFamily == TypeFamily.TIMESTAMP_TZ) {
      throw new MigrationException("Lossy timezone mapping for column '" + sourceTable + "."
        + source.name() + "' (" + source.typeName() + ", no timezone) -> '" + targetTable + "."
        + target.name() + "' (" + target.typeName() + "); use timestamp on the target or set "
        + "allow-lossy-type-mapping=true");
    }

    if (sourceFamily == TypeFamily.TIMESTAMP_TZ && targetFamily == TypeFamily.TIMESTAMP) {
      throw new MigrationException("Lossy timezone mapping for column '" + sourceTable + "."
        + source.name() + "' (" + source.typeName() + ") -> '" + targetTable + "."
        + target.name() + "' (" + target.typeName() + "); use timestamptz on the target or set "
        + "allow-lossy-type-mapping=true");
    }

    int precision = timestampPrecision(source);

    if (precision > 6 && !properties.isAllowTimestampPrecisionLoss()) {
      throw new MigrationException("Source column '" + sourceTable + "." + source.name()
        + "' (" + source.typeName() + ") has fractional precision " + precision
        + ", but PostgreSQL timestamp stores at most 6 digits. Set "
        + "allow-timestamp-precision-loss=true explicitly if rounding is acceptable");
    }
  }

  private int timestampPrecision(ColumnMetadata column) {
    String type = normalizedTypeName(column);
    java.util.regex.Matcher matcher =
      java.util.regex.Pattern.compile("TIMESTAMP\\s*\\((\\d+)\\)").matcher(type);

    if (matcher.find()) {
      return Integer.parseInt(matcher.group(1));
    }

    return type.startsWith("TIMESTAMP") ? 6 : 0;
  }

  private TypeFamily sourceFamily(ColumnMetadata column) {
    String type = normalizedTypeName(column);

    if (type.startsWith("INTERVAL")) {
      return TypeFamily.INTERVAL;
    }

    if (type.contains("TIMESTAMP")) {
      if (type.contains("WITH TIME ZONE") && !type.contains("LOCAL TIME ZONE")) {
        return TypeFamily.TIMESTAMP_TZ;
      }

      return TypeFamily.TIMESTAMP;
    }

    if (type.equals("DATE") || column.jdbcType() == Types.DATE
      || column.jdbcType() == Types.TIMESTAMP || column.jdbcType() == Types.TIMESTAMP_WITH_TIMEZONE) {
      return column.jdbcType() == Types.TIMESTAMP_WITH_TIMEZONE
        ? TypeFamily.TIMESTAMP_TZ : TypeFamily.TIMESTAMP;
    }

    if (column.jdbcType() == Types.TIME || column.jdbcType() == Types.TIME_WITH_TIMEZONE) {
      return TypeFamily.TIME;
    }

    if (type.contains("BINARY_FLOAT") || type.contains("BINARY_DOUBLE") || type.startsWith("FLOAT")
      || type.startsWith("REAL") || type.startsWith("DOUBLE") || column.jdbcType() == Types.FLOAT
      || column.jdbcType() == Types.REAL || column.jdbcType() == Types.DOUBLE) {
      return TypeFamily.APPROX_NUMERIC;
    }

    if (isNumericJdbcType(column.jdbcType()) || type.equals("NUMBER")) {
      return TypeFamily.EXACT_NUMERIC;
    }

    if (column.jdbcType() == Types.BOOLEAN || column.jdbcType() == Types.BIT
      || type.equals("BOOLEAN")) {
      return TypeFamily.BOOLEAN;
    }

    if (isTextJdbcType(column.jdbcType()) || type.equals("ROWID")) {
      return TypeFamily.TEXT;
    }

    if (isBinaryJdbcType(column.jdbcType()) || type.contains("RAW")) {
      return TypeFamily.BINARY;
    }

    return TypeFamily.OTHER;
  }

  private TypeFamily targetFamily(ColumnMetadata column) {
    String type = normalizedTypeName(column);

    if (type.equals("JSON") || type.equals("JSONB")) {
      return TypeFamily.JSON;
    }

    if (type.startsWith("INTERVAL")) {
      return TypeFamily.INTERVAL;
    }

    if (type.equals("TIMESTAMPTZ") || type.contains("WITH TIME ZONE")
      || column.jdbcType() == Types.TIMESTAMP_WITH_TIMEZONE) {
      return TypeFamily.TIMESTAMP_TZ;
    }

    if (type.startsWith("TIMESTAMP") || column.jdbcType() == Types.TIMESTAMP) {
      return TypeFamily.TIMESTAMP;
    }

    if (type.equals("DATE") || column.jdbcType() == Types.DATE) {
      return TypeFamily.DATE;
    }

    if (type.startsWith("TIME") || column.jdbcType() == Types.TIME
      || column.jdbcType() == Types.TIME_WITH_TIMEZONE) {
      return TypeFamily.TIME;
    }

    if (type.equals("REAL") || type.equals("DOUBLE PRECISION") || type.equals("FLOAT4")
      || type.equals("FLOAT8") || column.jdbcType() == Types.FLOAT
      || column.jdbcType() == Types.REAL || column.jdbcType() == Types.DOUBLE) {
      return TypeFamily.APPROX_NUMERIC;
    }

    if (isNumericJdbcType(column.jdbcType()) || type.equals("NUMERIC") || type.equals("DECIMAL")) {
      return TypeFamily.EXACT_NUMERIC;
    }

    if (type.equals("BOOL") || type.equals("BOOLEAN") || column.jdbcType() == Types.BOOLEAN
      || (column.jdbcType() == Types.BIT && !type.equals("BIT") && !type.startsWith("BIT("))) {
      return TypeFamily.BOOLEAN;
    }

    if (isTextJdbcType(column.jdbcType()) || type.equals("TEXT") || type.equals("NAME")) {
      return TypeFamily.TEXT;
    }

    if (isBinaryJdbcType(column.jdbcType()) || type.equals("BYTEA")) {
      return TypeFamily.BINARY;
    }

    return TypeFamily.OTHER;
  }

  private boolean isNumericJdbcType(int jdbcType) {
    return jdbcType == Types.NUMERIC || jdbcType == Types.DECIMAL || jdbcType == Types.TINYINT
      || jdbcType == Types.SMALLINT || jdbcType == Types.INTEGER || jdbcType == Types.BIGINT;
  }

  private boolean isTextJdbcType(int jdbcType) {
    return jdbcType == Types.CHAR || jdbcType == Types.VARCHAR || jdbcType == Types.LONGVARCHAR
      || jdbcType == Types.NCHAR || jdbcType == Types.NVARCHAR || jdbcType == Types.LONGNVARCHAR
      || jdbcType == Types.CLOB || jdbcType == Types.NCLOB;
  }

  private boolean isBinaryJdbcType(int jdbcType) {
    return jdbcType == Types.BINARY || jdbcType == Types.VARBINARY
      || jdbcType == Types.LONGVARBINARY || jdbcType == Types.BLOB;
  }

  private String normalizedTypeName(ColumnMetadata column) {
    return column.typeName() == null
      ? ""
      : column.typeName().trim().toUpperCase(Locale.ROOT);
  }

  private enum TypeFamily {
    EXACT_NUMERIC,
    APPROX_NUMERIC,
    BOOLEAN,
    TEXT,
    BINARY,
    DATE,
    TIMESTAMP,
    TIMESTAMP_TZ,
    TIME,
    INTERVAL,
    JSON,
    OTHER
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
