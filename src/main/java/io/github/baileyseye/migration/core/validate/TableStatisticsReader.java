package io.github.baileyseye.migration.core.validate;

import io.github.baileyseye.migration.config.BargeMigrationProperties;
import io.github.baileyseye.migration.core.exception.SourceAccessException;
import io.github.baileyseye.migration.core.exception.TargetAccessException;
import io.github.baileyseye.migration.core.metadata.MetadataProvider;
import io.github.baileyseye.migration.core.model.ColumnMetadata;
import io.github.baileyseye.migration.core.model.ColumnPlan;
import io.github.baileyseye.migration.core.model.ColumnStatistics;
import io.github.baileyseye.migration.core.model.TablePlan;
import io.github.baileyseye.migration.core.model.TableStatistics;
import io.github.baileyseye.migration.core.util.TemporalValues;
import io.github.baileyseye.migration.core.writer.TargetWriter;
import java.math.BigDecimal;
import java.sql.Types;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import org.springframework.jdbc.core.JdbcTemplate;

/**
 * Computes aggregate statistics for a source/target table pair.
 *
 * <p>The aggregates are deliberately type-aware: exact numerics get SUM/MIN/MAX, text and binary
 * columns get length sums, dates get MIN/MAX, boolean columns get a true-count. Every column also
 * gets a non-null count and, where the database supports it, a distinct count.
 */
public class TableStatisticsReader {

  private final JdbcTemplate sourceJdbcTemplate;
  private final JdbcTemplate targetJdbcTemplate;
  private final MetadataProvider metadataProvider;
  private final TargetWriter targetWriter;
  private final BargeMigrationProperties properties;

  public TableStatisticsReader(
    JdbcTemplate sourceJdbcTemplate,
    JdbcTemplate targetJdbcTemplate,
    MetadataProvider metadataProvider,
    TargetWriter targetWriter,
    BargeMigrationProperties properties) {
    this.sourceJdbcTemplate = sourceJdbcTemplate;
    this.targetJdbcTemplate = targetJdbcTemplate;
    this.metadataProvider = metadataProvider;
    this.targetWriter = targetWriter;
    this.properties = properties;
  }

  public Result read(TablePlan plan) {
    Map<String, ColumnMetadata> sourceColumns = byLowerName(metadataProvider.listColumns(plan.sourceTable()));
    Map<String, ColumnMetadata> targetColumns = byLowerName(targetWriter.listColumns(plan.targetTable()));
    List<ColumnSpec> specs = new ArrayList<>();

    for (ColumnPlan column : plan.columns()) {
      ColumnMetadata source = sourceColumns.get(column.sourceColumn().toLowerCase(Locale.ROOT));
      ColumnMetadata target = targetColumns.get(column.targetColumn().toLowerCase(Locale.ROOT));

      if (source == null || target == null) {
        continue;
      }

      specs.add(new ColumnSpec(column.targetColumn(), source, target, kind(source, target)));
    }

    TableStatistics sourceStatistics = read(sourceJdbcTemplate, plan.sourceTable(), specs, true);
    TableStatistics targetStatistics = read(targetJdbcTemplate, plan.targetTable(), specs, false);

    return new Result(plan.targetTable(), sourceStatistics, targetStatistics);
  }

  private TableStatistics read(
    JdbcTemplate jdbcTemplate,
    String table,
    List<ColumnSpec> specs,
    boolean source) {
    String sql = buildSql(table, specs, source);

    try {
      Map<String, Object> row = jdbcTemplate.queryForMap(sql);
      Map<String, ColumnStatistics> columns = new LinkedHashMap<>();

      for (int index = 0; index < specs.size(); index++) {
        columns.put(specs.get(index).targetColumn(), new ColumnStatistics(
          longValue(find(row, "nn_" + index)),
          longOrNull(find(row, "dc_" + index)),
          decimalOrNull(find(row, "sum_" + index)),
          canonical(find(row, "min_" + index), specs.get(index).kind()),
          canonical(find(row, "max_" + index), specs.get(index).kind()),
          longOrNull(find(row, "len_" + index)),
          longOrNull(find(row, "bl_" + index))));
      }

      return new TableStatistics(longValue(find(row, "row_count")), columns);
    } catch (RuntimeException exception) {
      String message = "Unable to compute " + (source ? "Oracle source" : "PostgreSQL target")
        + " statistics for table '" + table + "'";

      if (source) {
        throw new SourceAccessException(message, exception);
      }

      throw new TargetAccessException(message, exception);
    }
  }

  private String buildSql(String table, List<ColumnSpec> specs, boolean source) {
    StringBuilder sql = new StringBuilder("SELECT COUNT(*) AS row_count");

    for (int index = 0; index < specs.size(); index++) {
      ColumnSpec spec = specs.get(index);
      ColumnMetadata column = source ? spec.source() : spec.target();
      String quoted = quote(column.name());

      if (source && isLob(column)) {
        sql.append(", SUM(CASE WHEN ").append(quoted)
          .append(" IS NOT NULL THEN 1 ELSE 0 END) AS nn_").append(index);
      } else {
        sql.append(", COUNT(").append(quoted).append(") AS nn_").append(index);
      }

      boolean trimChar = isChar(spec.source()) || isChar(spec.target());

      switch (spec.kind()) {
        case NUMERIC -> sql
          .append(", SUM(").append(quoted).append(") AS sum_").append(index)
          .append(", MIN(").append(quoted).append(") AS min_").append(index)
          .append(", MAX(").append(quoted).append(") AS max_").append(index);
        case TEXT -> sql
          .append(", SUM(").append(lengthExpression(column, quoted, source, trimChar))
          .append(") AS len_").append(index);
        case TEXT_LOB, BINARY -> sql
          .append(", SUM(").append(lengthExpression(column, quoted, source, trimChar))
          .append(") AS len_").append(index);
        case DATE, TIMESTAMP, TIME, TIMESTAMP_TZ -> sql
          .append(", MIN(").append(quoted).append(") AS min_").append(index)
          .append(", MAX(").append(quoted).append(") AS max_").append(index);
        case BOOLEAN -> sql
          .append(", SUM(CASE WHEN ").append(booleanExpression(column, quoted, source))
          .append(" THEN 1 ELSE 0 END) AS bl_").append(index);
        case OTHER -> {
          // Non-null count is the only portable metric.
        }
        default -> {
          // Defensive default for future enum values.
        }
      }

      if (spec.kind() != ComparisonKind.TEXT_LOB && spec.kind() != ComparisonKind.BINARY
        && spec.kind() != ComparisonKind.BOOLEAN && spec.kind() != ComparisonKind.OTHER) {
        appendDistinctCount(sql, quoted, index);
      }
    }

    return sql.append(" FROM ").append(qualifiedTable(table, source)).toString();
  }

  private void appendDistinctCount(StringBuilder sql, String quoted, int index) {
    if (properties.isValidateDistinctCounts()) {
      sql.append(", COUNT(DISTINCT ").append(quoted).append(") AS dc_").append(index);
    }
  }

  private String lengthExpression(
    ColumnMetadata column,
    String quoted,
    boolean source,
    boolean trimChar) {
    if (source && isLob(column)) {
      return "DBMS_LOB.GETLENGTH(" + quoted + ")";
    }

    if (trimChar) {
      return "LENGTH(RTRIM(" + quoted + "))";
    }

    if (source && isBinary(column)) {
      return "UTL_RAW.LENGTH(" + quoted + ")";
    }

    return "LENGTH(" + quoted + ")";
  }

  private String booleanExpression(ColumnMetadata column, String quoted, boolean source) {
    if (isBoolean(column)) {
      return quoted;
    }

    if (isExactNumeric(column)) {
      return quoted + " <> 0";
    }

    if (isText(column)) {
      return "UPPER(TRIM(" + quoted + ")) IN ('Y', 'YES', 'T', 'TRUE', '1')";
    }

    return "1 = 0";
  }

  private ComparisonKind kind(ColumnMetadata source, ColumnMetadata target) {
    if (isExactNumeric(target)) {
      return isExactNumeric(source) ? ComparisonKind.NUMERIC : ComparisonKind.OTHER;
    }

    if (isBoolean(target)) {
      return isBoolean(source) || isExactNumeric(source) || isText(source)
        ? ComparisonKind.BOOLEAN
        : ComparisonKind.OTHER;
    }

    if (isDate(target)) {
      if (!isDate(source)) {
        return ComparisonKind.OTHER;
      }

      if (isTimestampWithTimeZone(target)) {
        return ComparisonKind.TIMESTAMP_TZ;
      }

      return switch (target.jdbcType()) {
        case Types.DATE -> ComparisonKind.DATE;
        case Types.TIME, Types.TIME_WITH_TIMEZONE -> ComparisonKind.TIME;
        case Types.TIMESTAMP_WITH_TIMEZONE -> ComparisonKind.TIMESTAMP_TZ;
        default -> ComparisonKind.TIMESTAMP;
      };
    }

    if (isBinary(target)) {
      return isBinary(source) || isText(source) ? ComparisonKind.BINARY : ComparisonKind.OTHER;
    }

    if (isText(target)) {
      if (isCharacterLob(source) || isCharacterLob(target)) {
        return ComparisonKind.TEXT_LOB;
      }

      return isText(source) ? ComparisonKind.TEXT : ComparisonKind.OTHER;
    }

    return ComparisonKind.OTHER;
  }

  private boolean isExactNumeric(ColumnMetadata column) {
    return switch (column.jdbcType()) {
      case Types.NUMERIC, Types.DECIMAL, Types.TINYINT, Types.SMALLINT,
        Types.INTEGER, Types.BIGINT -> true;
      default -> false;
    };
  }

  private boolean isBoolean(ColumnMetadata column) {
    String typeName = column.typeName() == null
      ? ""
      : column.typeName().trim().toLowerCase(Locale.ROOT);

    if (typeName.equals("bool") || typeName.equals("boolean")) {
      return true;
    }

    return column.jdbcType() == Types.BOOLEAN;
  }

  private boolean isDate(ColumnMetadata column) {
    return switch (column.jdbcType()) {
      case Types.DATE, Types.TIME, Types.TIMESTAMP,
        Types.TIME_WITH_TIMEZONE, Types.TIMESTAMP_WITH_TIMEZONE -> true;
      default -> false;
    };
  }

  private boolean isTimestampWithTimeZone(ColumnMetadata column) {
    if (column.jdbcType() == Types.TIMESTAMP_WITH_TIMEZONE) {
      return true;
    }

    String typeName = column.typeName() == null ? "" : column.typeName().toLowerCase(Locale.ROOT);

    return typeName.equals("timestamptz") || typeName.contains("with time zone");
  }

  private boolean isBinary(ColumnMetadata column) {
    return switch (column.jdbcType()) {
      case Types.BINARY, Types.VARBINARY, Types.LONGVARBINARY, Types.BLOB -> true;
      default -> false;
    };
  }

  private boolean isText(ColumnMetadata column) {
    return switch (column.jdbcType()) {
      case Types.CHAR, Types.VARCHAR, Types.LONGVARCHAR,
        Types.NCHAR, Types.NVARCHAR, Types.LONGNVARCHAR,
        Types.CLOB, Types.NCLOB, Types.SQLXML -> true;
      default -> false;
    };
  }

  private boolean isChar(ColumnMetadata column) {
    return column.jdbcType() == Types.CHAR || column.jdbcType() == Types.NCHAR;
  }

  private boolean isCharacterLob(ColumnMetadata column) {
    return column.jdbcType() == Types.CLOB || column.jdbcType() == Types.NCLOB;
  }

  private boolean isLob(ColumnMetadata column) {
    return isCharacterLob(column) || column.jdbcType() == Types.BLOB;
  }

  private Map<String, ColumnMetadata> byLowerName(List<ColumnMetadata> columns) {
    Map<String, ColumnMetadata> result = new LinkedHashMap<>();

    for (ColumnMetadata column : columns) {
      result.put(column.name().toLowerCase(Locale.ROOT), column);
    }

    return result;
  }

  private String qualifiedTable(String table, boolean source) {
    String configured = source
      ? properties.getSource().getSchema()
      : properties.getTarget().getSchema();

    if ((configured == null || configured.isBlank()) && source) {
      configured = properties.getSource().getUsername();
    }

    if (configured == null || configured.isBlank()) {
      return quote(table);
    }

    String schema = source
      ? configured.trim().toUpperCase(Locale.ROOT)
      : configured.trim();

    return quote(schema) + "." + quote(table);
  }

  private String quote(String identifier) {
    return "\"" + identifier.replace("\"", "\"\"") + "\"";
  }

  private Object find(Map<String, Object> row, String key) {
    Object direct = row.get(key);

    if (direct != null || row.containsKey(key)) {
      return direct;
    }

    return row.entrySet().stream()
      .filter(entry -> entry.getKey().equalsIgnoreCase(key))
      .map(Map.Entry::getValue)
      .findFirst()
      .orElse(null);
  }

  private long longValue(Object value) {
    return value instanceof Number number ? number.longValue() : 0L;
  }

  private Long longOrNull(Object value) {
    return value instanceof Number number ? number.longValue() : null;
  }

  private BigDecimal decimalOrNull(Object value) {
    if (value == null) {
      return null;
    }

    if (value instanceof BigDecimal decimal) {
      return decimal;
    }

    if (value instanceof Number number) {
      return new BigDecimal(number.toString());
    }

    return new BigDecimal(value.toString());
  }

  private String canonical(Object value, ComparisonKind kind) {
    if (value == null) {
      return null;
    }

    if (value instanceof BigDecimal decimal) {
      return decimal.stripTrailingZeros().toPlainString();
    }

    if (value instanceof Number number) {
      return new BigDecimal(number.toString()).stripTrailingZeros().toPlainString();
    }

    Object normalized = normalizeTemporal(value);

    return switch (kind) {
      case DATE -> dateValue(normalized);
      case TIMESTAMP -> timestampValue(normalized);
      case TIMESTAMP_TZ -> instantValue(normalized);
      case TIME -> timeValue(normalized);
      default -> normalized.toString();
    };
  }

  private Object normalizeTemporal(Object value) {
    String type = value.getClass().getName();

    if (type.equals("oracle.sql.TIMESTAMPTZ")) {
      try {
        return value.getClass().getMethod("offsetDateTimeValue").invoke(value);
      } catch (ReflectiveOperationException exception) {
        return value;
      }
    }

    if (!type.equals("oracle.sql.DATE") && !type.equals("oracle.sql.TIMESTAMP")) {
      return value;
    }

    try {
      return value.getClass().getMethod("timestampValue").invoke(value);
    } catch (ReflectiveOperationException exception) {
      return value;
    }
  }

  private String dateValue(Object value) {
    if (value instanceof java.sql.Timestamp timestamp) {
      return timestamp.toLocalDateTime().toLocalDate().toString();
    }

    if (value instanceof java.sql.Date date) {
      return date.toLocalDate().toString();
    }

    if (value instanceof LocalDateTime dateTime) {
      return dateTime.toLocalDate().toString();
    }

    if (value instanceof OffsetDateTime dateTime) {
      return dateTime.toLocalDate().toString();
    }

    return value.toString();
  }

  private String timestampValue(Object value) {
    if (value instanceof java.sql.Timestamp timestamp) {
      return TemporalValues.roundToMicros(timestamp.toLocalDateTime()).toString();
    }

    if (value instanceof java.sql.Date date) {
      return date.toLocalDate().atStartOfDay().toString();
    }

    if (value instanceof LocalDateTime dateTime) {
      return TemporalValues.roundToMicros(dateTime).toString();
    }

    if (value instanceof OffsetDateTime dateTime) {
      return TemporalValues.roundToMicros(
        dateTime.withOffsetSameInstant(ZoneOffset.UTC).toLocalDateTime()).toString();
    }

    return value.toString();
  }

  private String instantValue(Object value) {
    if (value instanceof OffsetDateTime dateTime) {
      return TemporalValues.roundToMicros(dateTime.toInstant()).toString();
    }

    if (value instanceof java.sql.Timestamp timestamp) {
      return TemporalValues.roundToMicros(timestamp.toInstant()).toString();
    }

    if (value instanceof java.util.Date date) {
      return TemporalValues.roundToMicros(date.toInstant()).toString();
    }

    if (value instanceof LocalDateTime dateTime) {
      return TemporalValues.roundToMicros(dateTime.toInstant(ZoneOffset.UTC)).toString();
    }

    return value.toString();
  }

  private String timeValue(Object value) {
    if (value instanceof java.sql.Time time) {
      return time.toLocalTime().toString();
    }

    if (value instanceof java.sql.Timestamp timestamp) {
      return timestamp.toLocalDateTime().toLocalTime().toString();
    }

    return value.toString();
  }

  /** Statistics pair for one planned table. */
  public record Result(String table, TableStatistics source, TableStatistics target) {
  }

  private record ColumnSpec(
    String targetColumn,
    ColumnMetadata source,
    ColumnMetadata target,
    ComparisonKind kind) {
  }

  private enum ComparisonKind {
    NUMERIC,
    TEXT,
    TEXT_LOB,
    BINARY,
    DATE,
    TIMESTAMP,
    TIMESTAMP_TZ,
    TIME,
    BOOLEAN,
    OTHER
  }
}
