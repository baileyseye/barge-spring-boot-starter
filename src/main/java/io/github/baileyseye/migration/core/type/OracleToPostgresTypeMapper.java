package io.github.baileyseye.migration.core.type;

import io.github.baileyseye.migration.core.model.ColumnMetadata;
import java.sql.Types;
import java.util.Locale;

/**
 * Maps Oracle column types to PostgreSQL column types.
 *
 * <p>The mapper works from JDBC metadata and falls back to the Oracle type name when JDBC reports a
 * generic type (for example {@code OTHER} for {@code XMLTYPE}).
 */
public class OracleToPostgresTypeMapper {

  private static final int MAX_VARCHAR_LENGTH = 10_485_760;

  /** Maps a metadata record to a PostgreSQL type suitable for a target DDL definition. */
  public String map(ColumnMetadata column) {
    return map(column.typeName(), column.jdbcType(), column.size(), column.decimalDigits());
  }

  /** Maps a single Oracle type to a PostgreSQL type. */
  public String map(String typeName, int jdbcType, int size, int scale) {
    String oracleType = typeName == null ? "" : typeName.toUpperCase(Locale.ROOT);

    if (oracleType.startsWith("TIMESTAMP")) {
      if (!oracleType.contains("TIME ZONE")) {
        return "timestamp";
      }

      return oracleType.contains("LOCAL TIME ZONE") ? "timestamp" : "timestamptz";
    }

    if (oracleType.startsWith("INTERVAL")) {
      return "interval";
    }

    if (oracleType.equals("DATE")) {
      return "timestamp";
    }

    if (oracleType.contains("BINARY_FLOAT")) {
      return "real";
    }

    if (oracleType.contains("BINARY_DOUBLE")) {
      return "double precision";
    }

    if (oracleType.equals("FLOAT") || oracleType.startsWith("FLOAT(")
      || oracleType.equals("REAL") || oracleType.equals("DOUBLE PRECISION")) {
      return "numeric";
    }

    return switch (jdbcType) {
      case Types.NUMERIC, Types.DECIMAL -> mapNumber(size, scale);
      case Types.TINYINT, Types.SMALLINT -> "smallint";
      case Types.INTEGER -> "integer";
      case Types.BIGINT -> "bigint";
      case Types.FLOAT, Types.REAL -> "real";
      case Types.DOUBLE -> "double precision";
      case Types.CHAR, Types.NCHAR -> "char(" + positive(size, 1) + ")";
      case Types.VARCHAR, Types.NVARCHAR -> mapVarchar(size);
      case Types.LONGVARCHAR, Types.LONGNVARCHAR, Types.CLOB, Types.NCLOB -> "text";
      case Types.BINARY, Types.VARBINARY, Types.LONGVARBINARY, Types.BLOB -> "bytea";
      case Types.DATE -> "date";
      case Types.TIME -> "time";
      case Types.TIME_WITH_TIMEZONE -> "time with time zone";
      case Types.TIMESTAMP -> "timestamp";
      case Types.TIMESTAMP_WITH_TIMEZONE -> "timestamptz";
      case Types.BOOLEAN, Types.BIT -> "boolean";
      case Types.SQLXML -> "xml";
      case Types.ROWID -> "varchar(18)";
      case Types.ARRAY -> "text[]";
      default -> mapByName(oracleType, size, scale);
    };
  }

  private String mapNumber(int precision, int scale) {
    if (scale == -127 || (precision <= 0 && scale < 0)) {
      return "numeric";
    }

    if (scale < 0) {
      return "numeric(" + positive(precision, 38) + "," + scale + ")";
    }

    if (scale > 0) {
      int safePrecision = positive(precision, 38);

      return "numeric(" + safePrecision + "," + scale + ")";
    }

    if (precision <= 0) {
      return "numeric";
    }

    if (precision <= 4) {
      return "smallint";
    }

    if (precision <= 9) {
      return "integer";
    }

    if (precision <= 18) {
      return "bigint";
    }

    return "numeric(" + precision + ")";
  }

  private String mapVarchar(int size) {
    if (size <= 0 || size > MAX_VARCHAR_LENGTH) {
      return "text";
    }

    return "varchar(" + size + ")";
  }

  private String mapByName(String oracleType, int size, int scale) {
    if (oracleType.contains("CHAR") || oracleType.contains("VARCHAR")) {
      return mapVarchar(size);
    }

    if (oracleType.contains("BINARY") || oracleType.contains("RAW") || oracleType.contains("BLOB")) {
      return "bytea";
    }

    if (oracleType.contains("NUMBER")) {
      return mapNumber(size, scale);
    }

    if (oracleType.contains("DATE") || oracleType.contains("TIMESTAMP")) {
      return "timestamp";
    }

    if (oracleType.contains("FLOAT") || oracleType.contains("REAL")) {
      return "real";
    }

    if (oracleType.contains("DOUBLE")) {
      return "double precision";
    }

    if (oracleType.contains("XML")) {
      return "xml";
    }

    return "text";
  }

  private int positive(int value, int fallback) {
    return value > 0 ? value : fallback;
  }
}
