package io.eyesyes.migration.core.plan;

import io.eyesyes.migration.config.EyesYesMigrationProperties;
import io.eyesyes.migration.core.exception.MigrationException;
import io.eyesyes.migration.core.metadata.MetadataProvider;
import io.eyesyes.migration.core.model.ColumnMetadata;
import io.eyesyes.migration.core.model.ColumnPlan;
import io.eyesyes.migration.core.model.PrimaryKeyMetadata;
import io.eyesyes.migration.core.model.TablePlan;
import io.eyesyes.migration.core.writer.TargetWriter;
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
 * <p>Columns are matched case-insensitively. Target-only columns are allowed when they are nullable,
 * have a default or are identity columns. Tables are ordered by their target foreign keys so that
 * parents are loaded first.
 */
public class TablePlanner {

  private static final Logger log = LoggerFactory.getLogger(TablePlanner.class);
  private static final Set<Integer> INTEGER_KEY_TYPES = Set.of(
    Types.TINYINT, Types.SMALLINT, Types.INTEGER, Types.BIGINT, Types.NUMERIC, Types.DECIMAL);

  private final MetadataProvider metadataProvider;
  private final TargetWriter targetWriter;
  private final EyesYesMigrationProperties properties;

  public TablePlanner(
    MetadataProvider metadataProvider,
    TargetWriter targetWriter,
    EyesYesMigrationProperties properties
  ) {
    this.metadataProvider = metadataProvider;
    this.targetWriter = targetWriter;
    this.properties = properties;
  }

  /** Builds plans for all eligible tables, optionally restricted to one table. */
  public List<TablePlan> buildPlans(String requestedTable) {
    Set<String> include = lowerSet(properties.getIncludeTables());
    Set<String> exclude = lowerSet(properties.getExcludeTables());
    exclude.add("databasechangelog");
    exclude.add("databasechangeloglock");
    exclude.add("eyesyes_migration_job");

    if (requestedTable != null && !requestedTable.isBlank()) {
      include.clear();
      include.add(requestedTable.toLowerCase(Locale.ROOT));
    }

    Map<String, String> targetTablesByName = new LinkedHashMap<>();

    for (String targetTable : targetWriter.listTables()) {
      targetTablesByName.put(targetTable.toLowerCase(Locale.ROOT), targetTable);
    }

    Map<String, TablePlan> plansByTarget = new LinkedHashMap<>();

    for (String sourceTable : metadataProvider.listTables()) {
      String sourceLower = sourceTable.toLowerCase(Locale.ROOT);

      if (!include.isEmpty() && !include.contains(sourceLower)) {
        continue;
      }

      if (exclude.contains(sourceLower)) {
        continue;
      }

      String requestedTarget = sourceTable.toLowerCase(Locale.ROOT);
      String targetTable = targetTablesByName.get(requestedTarget);

      if (targetTable == null) {
        if (include.contains(sourceLower)) {
          throw new MigrationException("Target table '" + requestedTarget
            + "' for source table '" + sourceTable + "' does not exist");
        }

        log.debug("Skipping source table '{}': no target table named '{}'", sourceTable, requestedTarget);
        continue;
      }

      TablePlan plan = buildPlan(sourceTable, targetTable);
      plansByTarget.put(targetTable.toLowerCase(Locale.ROOT), plan);
    }

    if (requestedTable != null && !requestedTable.isBlank() && plansByTarget.isEmpty()) {
      throw new MigrationException("Requested table '" + requestedTable + "' was not found in the source");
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
    List<ColumnPlan> columns = new ArrayList<>();

    for (ColumnMetadata targetColumn : targetColumns) {
      ColumnMetadata sourceColumn = sourceByName.get(targetColumn.name().toLowerCase(Locale.ROOT));

      if (sourceColumn == null) {
        if (!targetColumn.nullable() && !targetColumn.hasDefault() && !targetColumn.autoIncrement()) {
          throw new MigrationException("Target column '" + targetTable + "." + targetColumn.name()
            + "' is required but missing in source table '" + sourceTable + "'");
        }

        continue;
      }

      columns.add(new ColumnPlan(sourceColumn.name(), targetColumn.name(), targetColumn.typeName()));
    }

    if (columns.isEmpty()) {
      throw new MigrationException("No common columns between source '" + sourceTable
        + "' and target '" + targetTable + "'");
    }

    Optional<PrimaryKeyMetadata> primaryKey = metadataProvider.primaryKey(sourceTable);
    String sourceKey = null;
    String targetKey = null;

    if (primaryKey.isPresent() && primaryKey.get().singleColumn()) {
      String candidate = primaryKey.get().columns().get(0);
      ColumnMetadata sourceKeyMetadata = sourceByName.get(candidate.toLowerCase(Locale.ROOT));
      ColumnMetadata targetKeyMetadata = targetByName.get(candidate.toLowerCase(Locale.ROOT));

      if (sourceKeyMetadata != null && targetKeyMetadata != null
        && isIntegerKey(sourceKeyMetadata) && isIntegerKey(targetKeyMetadata)) {
        sourceKey = sourceKeyMetadata.name();
        targetKey = targetKeyMetadata.name();
      }
    }

    return new TablePlan(sourceTable, targetTable, columns, sourceKey, targetKey);
  }

  private List<TablePlan> orderByForeignKeys(Map<String, TablePlan> plansByTarget) {
    Map<String, Set<String>> dependencies = new HashMap<>();

    for (TablePlan plan : plansByTarget.values()) {
      Set<String> parents = new LinkedHashSet<>();

      for (String referenced : targetWriter.referencedTables(plan.targetTable())) {
        String parent = referenced.toLowerCase(Locale.ROOT);

        if (plansByTarget.containsKey(parent)) {
          parents.add(parent);
        }
      }

      dependencies.put(plan.targetTable().toLowerCase(Locale.ROOT), parents);
    }

    List<TablePlan> ordered = new ArrayList<>();
    Set<String> visiting = new HashSet<>();
    Set<String> visited = new HashSet<>();

    for (String table : plansByTarget.keySet()) {
      visit(table, plansByTarget, dependencies, visiting, visited, ordered);
    }

    return ordered;
  }

  private void visit(
    String table,
    Map<String, TablePlan> plans,
    Map<String, Set<String>> dependencies,
    Set<String> visiting,
    Set<String> visited,
    List<TablePlan> ordered
  ) {
    if (visited.contains(table)) {
      return;
    }

    if (!visiting.add(table)) {
      throw new MigrationException("Cyclic foreign keys around target table '" + table
        + "'. Migrate the tables separately or load with constraints deferred.");
    }

    for (String parent : dependencies.getOrDefault(table, Set.of())) {
      visit(parent, plans, dependencies, visiting, visited, ordered);
    }

    visiting.remove(table);
    visited.add(table);
    ordered.add(plans.get(table));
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
      result.add(value.toLowerCase(Locale.ROOT));
    }

    return result;
  }

  private boolean isIntegerKey(ColumnMetadata column) {
    return INTEGER_KEY_TYPES.contains(column.jdbcType()) && column.decimalDigits() == 0;
  }
}
