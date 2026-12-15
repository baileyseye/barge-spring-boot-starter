package io.github.baileyseye.migration.core.plan;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import io.github.baileyseye.migration.config.BargeMigrationProperties;
import io.github.baileyseye.migration.core.exception.MigrationException;
import io.github.baileyseye.migration.core.metadata.MetadataProvider;
import io.github.baileyseye.migration.core.model.ColumnMetadata;
import io.github.baileyseye.migration.core.model.PrimaryKeyMetadata;
import io.github.baileyseye.migration.core.model.TablePlan;
import io.github.baileyseye.migration.core.writer.TargetWriter;
import java.math.BigDecimal;
import java.sql.Types;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.Test;

class TablePlannerTest {

  private final MetadataProvider metadataProvider = mock(MetadataProvider.class);
  private final TargetWriter targetWriter = mock(TargetWriter.class);
  private final BargeMigrationProperties properties = new BargeMigrationProperties();
  private final TablePlanner planner = new TablePlanner(metadataProvider, targetWriter, properties);

  @Test
  void mapsTableAndColumnsCaseInsensitively() {
    givenTables("LEGACY_USERS");
    givenTargetTables("app_users");
    givenColumns("LEGACY_USERS", column("ID", Types.NUMERIC), column("LEGACY_NAME", Types.VARCHAR));
    givenColumns("app_users", column("id", Types.BIGINT), column("name", Types.VARCHAR));
    givenPrimaryKey("LEGACY_USERS", "ID");
    properties.getTableMapping().put("legacy_users", "app_users");
    properties.getColumnMapping().put("legacy_users", Map.of("legacy_name", "name"));

    List<TablePlan> plans = planner.buildPlans(null);

    assertThat(plans).hasSize(1);
    TablePlan plan = plans.get(0);
    assertThat(plan.sourceTable()).isEqualTo("LEGACY_USERS");
    assertThat(plan.targetTable()).isEqualTo("app_users");
    assertThat(plan.keyset()).isTrue();
    assertThat(plan.columns()).extracting("targetColumn").containsExactly("id", "name");
    assertThat(plan.columns()).extracting("sourceColumn").containsExactly("ID", "LEGACY_NAME");
  }

  @Test
  void rejectsTwoSourcesMappingToTheSameTarget() {
    givenTables("A", "B");
    givenTargetTables("shared");
    givenColumns("A", column("ID", Types.NUMERIC));
    givenColumns("B", column("ID", Types.NUMERIC));
    givenColumns("shared", column("id", Types.BIGINT));
    properties.getTableMapping().put("A", "shared");
    properties.getTableMapping().put("B", "shared");

    assertThatThrownBy(() -> planner.buildPlans(null))
      .isInstanceOf(MigrationException.class)
      .hasMessageContaining("both map to target table");
  }

  @Test
  void rejectsTableMappingToAMissingTargetTable() {
    givenTables("LEGACY");
    givenTargetTables("known");
    givenColumns("LEGACY", column("ID", Types.NUMERIC));
    properties.getTableMapping().put("LEGACY", "missing");

    assertThatThrownBy(() -> planner.buildPlans("LEGACY"))
      .isInstanceOf(MigrationException.class)
      .hasMessageContaining("does not exist");
  }

  @Test
  void rejectsColumnMappingToAMissingTargetColumn() {
    givenTables("LEGACY");
    givenTargetTables("app");
    givenColumns("LEGACY", column("ID", Types.NUMERIC), column("OLD", Types.VARCHAR));
    givenColumns("app", column("id", Types.BIGINT));
    properties.getTableMapping().put("LEGACY", "app");
    properties.getColumnMapping().put("LEGACY", Map.of("OLD", "missing"));

    assertThatThrownBy(() -> planner.buildPlans(null))
      .isInstanceOf(MigrationException.class)
      .hasMessageContaining("Mapped target column");
  }

  @Test
  void failsOnSourceColumnsThatHaveNoTargetColumnByDefault() {
    givenTables("LEGACY");
    givenTargetTables("app");
    givenColumns("LEGACY", column("ID", Types.NUMERIC), column("OLD_COLUMN", Types.VARCHAR));
    givenColumns("app", column("id", Types.BIGINT));
    givenPrimaryKey("LEGACY", "ID");
    properties.getTableMapping().put("LEGACY", "app");

    assertThatThrownBy(() -> planner.buildPlans(null))
      .isInstanceOf(MigrationException.class)
      .hasMessageContaining("OLD_COLUMN")
      .hasMessageContaining("fail-on-missing-target-column");
  }

  @Test
  void ignoresSourceColumnsThatDoNotExistInTargetWhenStrictCoverageIsDisabled() {
    givenTables("LEGACY");
    givenTargetTables("app");
    givenColumns("LEGACY", column("ID", Types.NUMERIC), column("OLD_COLUMN", Types.VARCHAR));
    givenColumns("app", column("id", Types.BIGINT));
    givenPrimaryKey("LEGACY", "ID");
    properties.setFailOnMissingTargetColumn(false);
    properties.getTableMapping().put("LEGACY", "app");

    List<TablePlan> plans = planner.buildPlans(null);

    assertThat(plans).singleElement().satisfies(plan -> {
      assertThat(plan.columns()).extracting("sourceColumn").containsExactly("ID");
      assertThat(plan.columns()).extracting("targetColumn").containsExactly("id");
    });
    assertThat(planner.drainPlanningNotes())
      .anyMatch(note -> note.contains("OLD_COLUMN") && note.contains("skipped"));
  }

  @Test
  void failsWhenAnEligibleSourceTableHasNoTargetTableByDefault() {
    givenTables("LEGACY");
    givenTargetTables("other");
    givenColumns("LEGACY", column("ID", Types.NUMERIC));

    assertThatThrownBy(() -> planner.buildPlans(null))
      .isInstanceOf(MigrationException.class)
      .hasMessageContaining("does not exist")
      .hasMessageContaining("fail-on-missing-target-table");
  }

  @Test
  void failsWhenIncludeTablesContainsAnUnknownName() {
    givenTables("LEGACY");
    givenTargetTables("legacy");
    givenColumns("LEGACY", column("ID", Types.NUMERIC));
    givenColumns("legacy", column("id", Types.BIGINT));
    properties.setIncludeTables(List.of("TYPO"));

    assertThatThrownBy(() -> planner.buildPlans(null))
      .isInstanceOf(MigrationException.class)
      .hasMessageContaining("typo")
      .hasMessageContaining("does not match any source table");
  }

  @Test
  void rejectsUnknownOracleTypesDuringPlanning() {
    givenTables("LEGACY");
    givenTargetTables("legacy");
    when(metadataProvider.listColumns("LEGACY")).thenReturn(List.of(
      new ColumnMetadata("DATA", "ANYDATA", Types.OTHER, 0, 0, true, null, false)));
    when(targetWriter.listColumns("legacy")).thenReturn(List.of(
      new ColumnMetadata("data", "text", Types.VARCHAR, 100, 0, true, null, false)));

    assertThatThrownBy(() -> planner.buildPlans(null))
      .isInstanceOf(MigrationException.class)
      .hasMessageContaining("unsupported Oracle type")
      .hasMessageContaining("ANYDATA");
  }

  @Test
  void rejectsNarrowingNumericMapping() {
    givenTables("LEGACY");
    givenTargetTables("legacy");
    when(metadataProvider.listColumns("LEGACY")).thenReturn(List.of(
      new ColumnMetadata("AMOUNT", "NUMBER", Types.NUMERIC, 12, 4, true, null, false)));
    when(targetWriter.listColumns("legacy")).thenReturn(List.of(
      new ColumnMetadata("amount", "numeric", Types.NUMERIC, 10, 2, true, null, false)));

    assertThatThrownBy(() -> planner.buildPlans(null))
      .isInstanceOf(MigrationException.class)
      .hasMessageContaining("Narrowing numeric mapping")
      .hasMessageContaining("AMOUNT");
  }

  @Test
  void rejectsTimestampPrecisionLossByDefaultAndAllowsItExplicitly() {
    givenTables("LEGACY");
    givenTargetTables("legacy");
    when(metadataProvider.listColumns("LEGACY")).thenReturn(List.of(
      new ColumnMetadata("TS", "TIMESTAMP(9)", Types.TIMESTAMP, 0, 9, true, null, false)));
    when(targetWriter.listColumns("legacy")).thenReturn(List.of(
      new ColumnMetadata("ts", "timestamp", Types.TIMESTAMP, 29, 6, true, null, false)));

    assertThatThrownBy(() -> planner.buildPlans(null))
      .isInstanceOf(MigrationException.class)
      .hasMessageContaining("fractional precision 9")
      .hasMessageContaining("allow-timestamp-precision-loss");

    properties.setAllowTimestampPrecisionLoss(true);

    assertThat(planner.buildPlans(null)).hasSize(1);
  }

  @Test
  void validatesGeneratedTargetColumnsWithoutWritingThem() {
    givenTables("LEGACY");
    givenTargetTables("legacy");
    when(metadataProvider.listColumns("LEGACY")).thenReturn(List.of(
      column("ID", Types.NUMERIC),
      new ColumnMetadata("DOUBLED", "VARCHAR2", Types.VARCHAR, 40, 0, true, null, false)));
    when(targetWriter.listColumns("legacy")).thenReturn(List.of(
      column("id", Types.BIGINT),
      new ColumnMetadata("doubled", "text", Types.VARCHAR, 40, 0, true, null, false, true)));

    List<TablePlan> plans = planner.buildPlans(null);

    assertThat(plans).singleElement().satisfies(plan -> {
      assertThat(plan.columns()).extracting("targetColumn").containsExactly("id");
      assertThat(plan.validationColumns()).extracting("targetColumn")
        .containsExactly("id", "doubled");
      assertThat(plan.validationOnlyColumns()).extracting("targetColumn")
        .containsExactly("doubled");
    });
  }

  @Test
  void rejectsUnmappedTargetColumnsWhenStrictModeIsEnabled() {
    givenTables("LEGACY");
    givenTargetTables("legacy");
    givenColumns("LEGACY", column("ID", Types.NUMERIC));
    when(targetWriter.listColumns("legacy")).thenReturn(List.of(
      column("id", Types.BIGINT),
      column("created_at", Types.TIMESTAMP, true, null, false)));
    properties.setFailOnUnmappedTargetColumn(true);

    assertThatThrownBy(() -> planner.buildPlans(null))
      .isInstanceOf(MigrationException.class)
      .hasMessageContaining("created_at")
      .hasMessageContaining("no source column");
  }

  @Test
  void allowsTextSourceToJsonTarget() {
    givenTables("LEGACY");
    givenTargetTables("legacy");
    when(metadataProvider.listColumns("LEGACY")).thenReturn(List.of(
      new ColumnMetadata("PAYLOAD", "VARCHAR2", Types.VARCHAR, 4000, 0, true, null, false)));
    when(targetWriter.listColumns("legacy")).thenReturn(List.of(
      new ColumnMetadata("payload", "jsonb", Types.OTHER, 0, 0, true, null, false)));

    assertThat(planner.buildPlans(null)).hasSize(1);
  }

  @Test
  void failsWhenIntegerPrimaryKeyHasNoTargetColumn() {
    givenTables("LEGACY");
    givenTargetTables("app");
    givenColumns("LEGACY", column("ID", Types.NUMERIC), column("NAME", Types.VARCHAR));
    givenColumns("app", column("name", Types.VARCHAR));
    givenPrimaryKey("LEGACY", "ID");
    properties.getTableMapping().put("LEGACY", "app");

    assertThatThrownBy(() -> planner.buildPlans(null))
      .isInstanceOf(MigrationException.class)
      .hasMessageContaining("Source primary key column")
      .hasMessageContaining("column-mapping");
  }

  @Test
  void allowsNonIntegerPrimaryKeyWithoutTargetColumnWhenCoverageIsRelaxed() {
    givenTables("LOG");
    givenTargetTables("log");
    givenColumns("LOG", column("CODE", Types.VARCHAR), column("VALUE", Types.VARCHAR));
    givenColumns("log", column("value", Types.VARCHAR));
    givenPrimaryKey("LOG", "CODE");
    properties.setFailOnMissingTargetColumn(false);

    List<TablePlan> plans = planner.buildPlans(null);

    assertThat(plans).singleElement().satisfies(plan -> {
      assertThat(plan.keyset()).isFalse();
      assertThat(plan.columns()).extracting("sourceColumn").containsExactly("VALUE");
    });
  }

  @Test
  void allowsTargetOnlyColumnsWhenNullableOrDefaulted() {
    givenTables("LEGACY");
    givenTargetTables("app");
    givenColumns("LEGACY", column("ID", Types.NUMERIC));
    givenColumns("app", column("id", Types.BIGINT),
      column("note", Types.VARCHAR, true, null, false),
      column("created_at", Types.TIMESTAMP, false, "now()", false));
    givenPrimaryKey("LEGACY", "ID");
    properties.getTableMapping().put("LEGACY", "app");

    assertThat(planner.buildPlans(null)).hasSize(1);
  }

  @Test
  void rejectsRequiredTargetOnlyColumn() {
    givenTables("LEGACY");
    givenTargetTables("app");
    givenColumns("LEGACY", column("ID", Types.NUMERIC));
    givenColumns("app", column("id", Types.BIGINT),
      column("mandatory", Types.VARCHAR, false, null, false));
    givenPrimaryKey("LEGACY", "ID");
    properties.getTableMapping().put("LEGACY", "app");

    assertThatThrownBy(() -> planner.buildPlans(null))
      .isInstanceOf(MigrationException.class)
      .hasMessageContaining("required but missing in source");
  }

  @Test
  void rejectsTwoSourceColumnsMappingToOneTargetColumn() {
    givenTables("LEGACY");
    givenTargetTables("app");
    givenColumns("LEGACY", column("ID", Types.NUMERIC), column("A", Types.VARCHAR),
      column("B", Types.VARCHAR));
    givenColumns("app", column("id", Types.BIGINT), column("name", Types.VARCHAR));
    givenPrimaryKey("LEGACY", "ID");
    properties.getTableMapping().put("LEGACY", "app");
    properties.getColumnMapping().put("LEGACY", Map.of("A", "name", "B", "name"));

    assertThatThrownBy(() -> planner.buildPlans(null))
      .isInstanceOf(MigrationException.class)
      .hasMessageContaining("both map to target column")
      .hasMessageContaining("name");
  }

  @Test
  void rejectsColumnMappingForAnUnknownSourceColumn() {
    givenTables("LEGACY");
    givenTargetTables("app");
    givenColumns("LEGACY", column("ID", Types.NUMERIC));
    givenColumns("app", column("id", Types.BIGINT));
    properties.getTableMapping().put("LEGACY", "app");
    properties.getColumnMapping().put("LEGACY", Map.of("TYPO_COLUMN", "id"));

    assertThatThrownBy(() -> planner.buildPlans(null))
      .isInstanceOf(MigrationException.class)
      .hasMessageContaining("unknown source column");
  }

  @Test
  void rejectsNumericKeysThatDoNotFitInALong() {
    givenTables("LEGACY");
    givenTargetTables("app");
    when(metadataProvider.listColumns("LEGACY")).thenReturn(List.of(
      column("ID", Types.NUMERIC, 38)));
    when(targetWriter.listColumns("app")).thenReturn(List.of(
      column("id", Types.BIGINT, 19)));
    givenPrimaryKey("LEGACY", "ID");
    properties.getTableMapping().put("LEGACY", "app");

    assertThatThrownBy(() -> planner.buildPlans(null))
      .isInstanceOf(MigrationException.class)
      .hasMessageContaining("64-bit range");
  }

  @Test
  void rejectsXmlTypeWithoutAnExplicitReader() {
    givenTables("LEGACY");
    givenTargetTables("app");
    when(metadataProvider.listColumns("LEGACY")).thenReturn(List.of(
      column("ID", Types.NUMERIC), column("DOC", "XMLTYPE", Types.OTHER)));
    when(targetWriter.listColumns("app")).thenReturn(List.of(
      column("id", Types.BIGINT), column("doc", "xml", Types.SQLXML)));
    properties.getTableMapping().put("LEGACY", "app");

    assertThatThrownBy(() -> planner.buildPlans(null))
      .isInstanceOf(MigrationException.class)
      .hasMessageContaining("XMLTYPE")
      .hasMessageContaining("XDB");
  }

  @Test
  void rejectsTimestampWithLocalTimeZone() {
    givenTables("LEGACY");
    givenTargetTables("app");
    when(metadataProvider.listColumns("LEGACY")).thenReturn(List.of(
      column("ID", Types.NUMERIC),
      column("TS", "TIMESTAMP(6) WITH LOCAL TIME ZONE", Types.TIMESTAMP)));
    when(targetWriter.listColumns("app")).thenReturn(List.of(
      column("id", Types.BIGINT), column("ts", Types.TIMESTAMP)));
    properties.getTableMapping().put("LEGACY", "app");

    assertThatThrownBy(() -> planner.buildPlans(null))
      .isInstanceOf(MigrationException.class)
      .hasMessageContaining("LOCAL TIME ZONE");
  }

  @Test
  void continuesWhenATableMappingEntryDoesNotMatchAnySourceTable() {
    givenTables("LEGACY");
    givenTargetTables("app");
    givenColumns("LEGACY", column("ID", Types.NUMERIC));
    givenColumns("app", column("id", Types.BIGINT));
    properties.getTableMapping().put("LEGACY", "app");
    properties.getTableMapping().put("TYPO_TABLE", "app");

    assertThat(planner.buildPlans(null)).hasSize(1);
  }

  @Test
  void excludesTablesByExactNameAndPrefixWildcard() {
    givenTables("KEEP", "AQ_INTERNAL", "AQ_QUEUE", "OTHER");
    givenTargetTables("keep", "other");
    givenColumns("KEEP", column("ID", Types.NUMERIC));
    givenColumns("OTHER", column("ID", Types.NUMERIC));
    givenColumns("keep", column("id", Types.BIGINT));
    givenColumns("other", column("id", Types.BIGINT));
    properties.setExcludeTables(List.of("AQ_*"));

    List<TablePlan> plans = planner.buildPlans(null);

    assertThat(plans).extracting(TablePlan::targetTable).containsExactlyInAnyOrder("keep", "other");
  }

  @Test
  void acceptsCyclicForeignKeysWhenPreLoadSqlIsConfigured() {
    givenCycle();
    properties.setPreLoadSql("classpath:sql/pre-load.sql");

    List<TablePlan> plans = planner.buildPlans(null);

    assertThat(plans).extracting(TablePlan::targetTable).containsExactly("b_table", "a_table");
  }

  @Test
  void rejectsCyclicForeignKeysWithoutPreLoadSql() {
    givenCycle();

    assertThatThrownBy(() -> planner.buildPlans(null))
      .isInstanceOf(MigrationException.class)
      .hasMessageContaining("Cyclic foreign keys");
  }

  @Test
  void acceptsSelfReferencingForeignKeyWithoutPreLoadSql() {
    givenTables("EMPLOYEES");
    givenTargetTables("employees");
    givenColumns("EMPLOYEES", column("ID", Types.NUMERIC), column("MANAGER_ID", Types.NUMERIC));
    givenColumns("employees", column("id", Types.BIGINT), column("manager_id", Types.BIGINT));
    givenPrimaryKey("EMPLOYEES", "ID");
    when(targetWriter.referencedTables("employees")).thenReturn(List.of("employees"));

    List<TablePlan> plans = planner.buildPlans(null);

    assertThat(plans).extracting(TablePlan::targetTable).containsExactly("employees");
  }

  @Test
  void rejectsBitTargetColumnsDuringPlanning() {
    givenTables("LEGACY");
    givenTargetTables("app");
    when(metadataProvider.listColumns("LEGACY")).thenReturn(List.of(column("ID", Types.NUMERIC)));
    when(targetWriter.listColumns("app")).thenReturn(List.of(column("id", "bit", Types.BIT)));
    givenPrimaryKey("LEGACY", "ID");
    properties.getTableMapping().put("LEGACY", "app");

    assertThatThrownBy(() -> planner.buildPlans(null))
      .isInstanceOf(MigrationException.class)
      .hasMessageContaining("PostgreSQL bit");
  }

  @Test
  void acceptsBooleanTargetColumns() {
    givenTables("LEGACY");
    givenTargetTables("app");
    when(metadataProvider.listColumns("LEGACY")).thenReturn(List.of(column("ID", Types.NUMERIC)));
    when(targetWriter.listColumns("app")).thenReturn(List.of(column("id", "bool", Types.BIT)));
    givenPrimaryKey("LEGACY", "ID");
    properties.getTableMapping().put("LEGACY", "app");

    List<TablePlan> plans = planner.buildPlans(null);

    assertThat(plans).singleElement().satisfies(plan ->
      assertThat(plan.columns()).extracting("targetTypeName").containsExactly("bool"));
  }

  @Test
  void findsSingleTableBySourceOrTargetName() {
    givenTables("LEGACY");
    givenTargetTables("app");
    givenColumns("LEGACY", column("ID", Types.NUMERIC));
    givenColumns("app", column("id", Types.BIGINT));
    properties.getTableMapping().put("LEGACY", "app");

    assertThat(planner.buildPlans("legacy")).extracting(TablePlan::targetTable)
      .containsExactly("app");
    assertThat(planner.buildPlans("APP")).extracting(TablePlan::targetTable)
      .containsExactly("app");
  }

  @Test
  void acceptsNumber19KeyWhenActualValuesFitLong() {
    givenTables("LEGACY");
    givenTargetTables("app");
    givenColumns("LEGACY", column("ID", Types.NUMERIC, 19));
    givenColumns("app", column("id", Types.BIGINT));
    givenPrimaryKey("LEGACY", "ID");
    properties.getTableMapping().put("LEGACY", "app");
    when(metadataProvider.numericRange("LEGACY", "ID"))
      .thenReturn(Optional.of(new MetadataProvider.NumericRange(
        BigDecimal.ONE, BigDecimal.valueOf(1_000))));

    List<TablePlan> plans = planner.buildPlans(null);

    assertThat(plans).hasSize(1);
    assertThat(plans.get(0).keyset()).isTrue();
  }

  @Test
  void rejectsNumber19KeyWhenActualValuesExceedLong() {
    givenTables("LEGACY");
    givenTargetTables("app");
    givenColumns("LEGACY", column("ID", Types.NUMERIC, 19));
    givenColumns("app", column("id", Types.BIGINT));
    givenPrimaryKey("LEGACY", "ID");
    properties.getTableMapping().put("LEGACY", "app");
    when(metadataProvider.numericRange("LEGACY", "ID"))
      .thenReturn(Optional.of(new MetadataProvider.NumericRange(
        BigDecimal.ONE, BigDecimal.valueOf(Long.MAX_VALUE).add(BigDecimal.ONE))));

    assertThatThrownBy(() -> planner.buildPlans(null))
      .isInstanceOf(MigrationException.class)
      .hasMessageContaining("exceeds the 64-bit range");
  }

  @Test
  void rejectsBfileColumnsDuringPlanning() {
    givenTables("LEGACY");
    givenTargetTables("legacy");
    when(metadataProvider.listColumns("LEGACY")).thenReturn(List.of(
      column("FILE_COL", "BFILE", Types.OTHER)));
    when(targetWriter.listColumns("legacy")).thenReturn(List.of(column("file_col", Types.VARCHAR)));

    assertThatThrownBy(() -> planner.buildPlans(null))
      .isInstanceOf(MigrationException.class)
      .hasMessageContaining("BFILE");
  }

  @Test
  void rejectsOracleLongColumnsDuringPlanning() {
    givenTables("LEGACY");
    givenTargetTables("legacy");
    when(metadataProvider.listColumns("LEGACY")).thenReturn(List.of(
      column("LONG_COL", "LONG", Types.LONGVARCHAR)));
    when(targetWriter.listColumns("legacy")).thenReturn(List.of(column("long_col", Types.VARCHAR)));

    assertThatThrownBy(() -> planner.buildPlans(null))
      .isInstanceOf(MigrationException.class)
      .hasMessageContaining("LONG");
  }

  @Test
  void rejectsOracleRefColumnsDuringPlanning() {
    givenTables("LEGACY");
    givenTargetTables("legacy");
    when(metadataProvider.listColumns("LEGACY")).thenReturn(List.of(
      column("REF_COL", "REF", Types.REF)));
    when(targetWriter.listColumns("legacy")).thenReturn(List.of(column("ref_col", Types.VARCHAR)));

    assertThatThrownBy(() -> planner.buildPlans(null))
      .isInstanceOf(MigrationException.class)
      .hasMessageContaining("REF");
  }

  @Test
  void acceptsPlainNumberPrimaryKeyWhenActualValuesAreIntegralLongs() {
    givenTables("LEGACY");
    givenTargetTables("app");
    when(metadataProvider.listColumns("LEGACY")).thenReturn(List.of(numberColumn("ID", 0, -127)));
    when(targetWriter.listColumns("app")).thenReturn(List.of(column("id", Types.BIGINT)));
    givenPrimaryKey("LEGACY", "ID");
    properties.getTableMapping().put("LEGACY", "app");
    when(metadataProvider.numericRange("LEGACY", "ID"))
      .thenReturn(Optional.of(new MetadataProvider.NumericRange(
        BigDecimal.ONE, BigDecimal.valueOf(20))));

    List<TablePlan> plans = planner.buildPlans(null);

    assertThat(plans).singleElement().satisfies(plan -> assertThat(plan.keyset()).isTrue());
  }

  @Test
  void rejectsPlainNumberPrimaryKeyWithFractionalValues() {
    givenTables("LEGACY");
    givenTargetTables("app");
    when(metadataProvider.listColumns("LEGACY")).thenReturn(List.of(numberColumn("ID", 0, -127)));
    when(targetWriter.listColumns("app")).thenReturn(List.of(column("id", Types.BIGINT)));
    givenPrimaryKey("LEGACY", "ID");
    properties.getTableMapping().put("LEGACY", "app");
    when(metadataProvider.numericRange("LEGACY", "ID"))
      .thenReturn(Optional.of(new MetadataProvider.NumericRange(
        BigDecimal.valueOf(1.5), BigDecimal.valueOf(2.5))));

    assertThatThrownBy(() -> planner.buildPlans(null))
      .isInstanceOf(MigrationException.class)
      .hasMessageContaining("non-integral");
  }

  @Test
  void rejectsPlainNumberPrimaryKeyAboveTheLongRange() {
    givenTables("LEGACY");
    givenTargetTables("app");
    when(metadataProvider.listColumns("LEGACY")).thenReturn(List.of(numberColumn("ID", 0, -127)));
    when(targetWriter.listColumns("app")).thenReturn(List.of(column("id", Types.BIGINT)));
    givenPrimaryKey("LEGACY", "ID");
    properties.getTableMapping().put("LEGACY", "app");
    when(metadataProvider.numericRange("LEGACY", "ID"))
      .thenReturn(Optional.of(new MetadataProvider.NumericRange(
        BigDecimal.ONE, BigDecimal.valueOf(Long.MAX_VALUE).add(BigDecimal.ONE))));

    assertThatThrownBy(() -> planner.buildPlans(null))
      .isInstanceOf(MigrationException.class)
      .hasMessageContaining("64-bit range");
  }

  @Test
  void rejectsNumber19KeyWhenTheActualRangeIsUnknown() {
    givenTables("LEGACY");
    givenTargetTables("app");
    givenColumns("LEGACY", column("ID", Types.NUMERIC, 19));
    givenColumns("app", column("id", Types.BIGINT));
    givenPrimaryKey("LEGACY", "ID");
    properties.getTableMapping().put("LEGACY", "app");
    when(metadataProvider.numericRange("LEGACY", "ID")).thenReturn(Optional.empty());

    assertThatThrownBy(() -> planner.buildPlans(null))
      .isInstanceOf(MigrationException.class)
      .hasMessageContaining("exceeds the 64-bit range");
  }

  @Test
  void groupsIndependentTablesIntoOneBatchAndChildrenIntoTheNext() {
    givenTables("PARENT", "CHILD", "OTHER");
    givenTargetTables("parent", "child", "other");
    givenColumns("PARENT", column("ID", Types.NUMERIC));
    givenColumns("CHILD", column("ID", Types.NUMERIC));
    givenColumns("OTHER", column("ID", Types.NUMERIC));
    givenColumns("parent", column("id", Types.BIGINT));
    givenColumns("child", column("id", Types.BIGINT));
    givenColumns("other", column("id", Types.BIGINT));
    when(targetWriter.referencedTables("child")).thenReturn(List.of("parent"));

    List<List<TablePlan>> batches = planner.buildPlanBatches(null);

    assertThat(batches).hasSize(2);
    assertThat(batches.get(0)).extracting(TablePlan::targetTable)
      .containsExactlyInAnyOrder("parent", "other");
    assertThat(batches.get(1)).extracting(TablePlan::targetTable).containsExactly("child");
  }

  @Test
  void fallsBackToSequentialBatchesForAForeignKeyCycle() {
    givenCycle();
    properties.setPreLoadSql("classpath:sql/pre-load.sql");

    List<List<TablePlan>> batches = planner.buildPlanBatches(null);

    assertThat(batches).extracting(List::size).containsOnly(1);
    assertThat(batches).hasSize(2);
  }

  @Test
  void rejectsNarrowingCharacterMapping() {
    givenTables("LEGACY");
    givenTargetTables("legacy");
    when(metadataProvider.listColumns("LEGACY")).thenReturn(List.of(
      new ColumnMetadata("NAME", "VARCHAR2", Types.VARCHAR, 4000, 0, true, null, false)));
    when(targetWriter.listColumns("legacy")).thenReturn(List.of(
      new ColumnMetadata("name", "varchar", Types.VARCHAR, 100, 0, true, null, false)));

    assertThatThrownBy(() -> planner.buildPlans(null))
      .isInstanceOf(MigrationException.class)
      .hasMessageContaining("Narrowing character mapping")
      .hasMessageContaining("NAME");
  }

  @Test
  void rejectsBinaryDoubleIntoReal() {
    givenTables("LEGACY");
    givenTargetTables("legacy");
    when(metadataProvider.listColumns("LEGACY")).thenReturn(List.of(
      new ColumnMetadata("VALUE", "BINARY_DOUBLE", Types.DOUBLE, 0, 0, true, null, false)));
    when(targetWriter.listColumns("legacy")).thenReturn(List.of(
      new ColumnMetadata("value", "real", Types.REAL, 24, 0, true, null, false)));

    assertThatThrownBy(() -> planner.buildPlans(null))
      .isInstanceOf(MigrationException.class)
      .hasMessageContaining("Lossy floating-point mapping");
  }

  @Test
  void allowsOracleFloatIntoNumeric() {
    givenTables("LEGACY");
    givenTargetTables("legacy");
    when(metadataProvider.listColumns("LEGACY")).thenReturn(List.of(
      new ColumnMetadata("VALUE", "FLOAT", Types.FLOAT, 0, 0, true, null, false)));
    when(targetWriter.listColumns("legacy")).thenReturn(List.of(
      new ColumnMetadata("value", "numeric", Types.NUMERIC, 0, 0, true, null, false)));

    assertThat(planner.buildPlans(null)).hasSize(1);
  }

  @Test
  void allowsLossyTypeMappingsWhenExplicitlyEnabled() {
    givenTables("LEGACY");
    givenTargetTables("legacy");
    when(metadataProvider.listColumns("LEGACY")).thenReturn(List.of(
      new ColumnMetadata("AMOUNT", "NUMBER", Types.NUMERIC, 12, 4, true, null, false)));
    when(targetWriter.listColumns("legacy")).thenReturn(List.of(
      new ColumnMetadata("amount", "numeric", Types.NUMERIC, 10, 2, true, null, false)));

    properties.setAllowLossyTypeMapping(true);

    assertThat(planner.buildPlans(null)).hasSize(1);
  }

  private void givenCycle() {
    givenTables("A_TABLE", "B_TABLE");
    givenTargetTables("a_table", "b_table");
    givenColumns("A_TABLE", column("ID", Types.NUMERIC));
    givenColumns("B_TABLE", column("ID", Types.NUMERIC));
    givenColumns("a_table", column("id", Types.BIGINT));
    givenColumns("b_table", column("id", Types.BIGINT));
    when(targetWriter.referencedTables("a_table")).thenReturn(List.of("b_table"));
    when(targetWriter.referencedTables("b_table")).thenReturn(List.of("a_table"));
  }

  private void givenTables(String... tables) {
    when(metadataProvider.listTables()).thenReturn(List.of(tables));
  }

  private void givenTargetTables(String... tables) {
    when(targetWriter.listTables()).thenReturn(List.of(tables));
  }

  private void givenColumns(String table, ColumnMetadata... columns) {
    when(metadataProvider.listColumns(table)).thenReturn(List.of(columns));
    when(targetWriter.listColumns(table)).thenReturn(List.of(columns));
  }

  private void givenPrimaryKey(String table, String column) {
    when(metadataProvider.primaryKey(table)).thenReturn(Optional.of(
      new PrimaryKeyMetadata("PK_" + table, List.of(column))));
  }

  private ColumnMetadata column(String name, int jdbcType) {
    return column(name, jdbcType, false, null, false);
  }

  private ColumnMetadata column(
    String name,
    int jdbcType,
    boolean nullable,
    String defaultValue,
    boolean autoIncrement) {
    return new ColumnMetadata(name, typeNameFor(jdbcType), jdbcType, 10, 0, nullable, defaultValue,
      autoIncrement);
  }

  private ColumnMetadata column(String name, String typeName, int jdbcType) {
    return new ColumnMetadata(name, typeName, jdbcType, 10, 0, false, null, false);
  }

  private ColumnMetadata column(String name, int jdbcType, int size) {
    return new ColumnMetadata(name, typeNameFor(jdbcType), jdbcType, size, 0, false, null, false);
  }

  private String typeNameFor(int jdbcType) {
    return switch (jdbcType) {
      case Types.NUMERIC, Types.DECIMAL, Types.TINYINT, Types.SMALLINT, Types.INTEGER,
        Types.BIGINT -> "NUMBER";
      case Types.VARCHAR, Types.NVARCHAR, Types.LONGVARCHAR -> "VARCHAR2";
      case Types.CHAR, Types.NCHAR -> "CHAR";
      case Types.TIMESTAMP -> "TIMESTAMP";
      case Types.TIMESTAMP_WITH_TIMEZONE -> "TIMESTAMP WITH TIME ZONE";
      case Types.DATE -> "DATE";
      case Types.BOOLEAN, Types.BIT -> "BOOLEAN";
      case Types.BLOB -> "BLOB";
      case Types.CLOB -> "CLOB";
      case Types.BINARY, Types.VARBINARY -> "RAW";
      default -> "NUMBER";
    };
  }

  private ColumnMetadata numberColumn(String name, int size, int scale) {
    return new ColumnMetadata(name, "NUMBER", Types.NUMERIC, size, scale, false, null, false);
  }
}
