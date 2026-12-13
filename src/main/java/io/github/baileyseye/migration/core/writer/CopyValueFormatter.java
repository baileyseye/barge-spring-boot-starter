package io.github.baileyseye.migration.core.writer;

import io.github.baileyseye.migration.core.exception.MigrationException;
import java.math.BigDecimal;
import java.math.BigInteger;
import java.sql.Blob;
import java.sql.Clob;
import java.sql.SQLXML;
import java.sql.Timestamp;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.OffsetDateTime;
import java.util.Date;
import java.util.HexFormat;
import java.util.Locale;

/**
 * Formats a JDBC value as a PostgreSQL COPY CSV field.
 *
 * <p>Every non-null value is quoted, which protects commas and newlines and lets PostgreSQL coerce
 * numbers, dates and booleans from their text form. {@code null} is emitted as an empty unquoted
 * field because the COPY statement uses {@code NULL ''}.
 */
public class CopyValueFormatter {

  public String format(Object value, String targetTypeName) {
    if (value == null) {
      return "";
    }

    String targetType = targetTypeName == null ? "" : targetTypeName.toLowerCase(Locale.ROOT);
    Object normalized = normalize(value, targetType);

    return quote(String.valueOf(normalized));
  }

  /**
   * Converts a value for a JDBC {@code setObject} call using the target column type.
   *
   * <p>Unlike {@link #format(Object, String)} this keeps the value in its natural JDBC form, but
   * still applies conversions that the PostgreSQL driver cannot infer, such as Oracle numeric
   * flags stored into a {@code boolean} column.
   */
  public Object toJdbcValue(Object value, String targetTypeName) {
    if (value == null) {
      return null;
    }

    if (value instanceof Clob clob) {
      return readClob(clob);
    }

    if (value instanceof Blob blob) {
      return readBlob(blob);
    }

    if (value instanceof SQLXML sqlxml) {
      return readSqlXml(sqlxml);
    }

    String targetType = targetTypeName == null ? "" : targetTypeName.toLowerCase(Locale.ROOT);

    if (isBoolean(targetType)) {
      return Boolean.parseBoolean(booleanValue(value));
    }

    return value;
  }

  private Object normalize(Object value, String targetType) {
    if (value instanceof byte[] bytes) {
      return "\\x" + HexFormat.of().formatHex(bytes);
    }

    if (value instanceof Clob clob) {
      return readClob(clob);
    }

    if (value instanceof Blob blob) {
      return "\\x" + HexFormat.of().formatHex(readBlob(blob));
    }

    if (value instanceof SQLXML sqlxml) {
      return readSqlXml(sqlxml);
    }

    if (value instanceof java.sql.Array || value instanceof java.sql.Struct || value instanceof java.sql.Ref) {
      throw new MigrationException("JDBC type " + value.getClass().getName()
        + " is not supported by the generic migration path");
    }

    if (isBoolean(targetType)) {
      return booleanValue(value);
    }

    if (value instanceof LocalDateTime dateTime) {
      return Timestamp.valueOf(dateTime).toString();
    }

    if (value instanceof Timestamp timestamp) {
      return timestamp.toString();
    }

    if (value instanceof LocalDate || value instanceof LocalTime
      || value instanceof OffsetDateTime
      || value instanceof java.sql.Date || value instanceof java.sql.Time) {
      return value.toString();
    }

    if (value instanceof Date date) {
      return new Timestamp(date.getTime()).toString();
    }

    if (value instanceof BigDecimal decimal) {
      return decimal.toPlainString();
    }

    if (value instanceof Boolean || value instanceof Number) {
      return value.toString();
    }

    return value;
  }

  private String booleanValue(Object value) {
    if (value instanceof Boolean bool) {
      return bool.toString();
    }

    if (value instanceof Number number) {
      return numericBoolean(number) ? "true" : "false";
    }

    String text = value.toString().trim().toLowerCase(Locale.ROOT);

    if ("0".equals(text) || "false".equals(text) || "n".equals(text)
      || "no".equals(text) || "f".equals(text)) {
      return "false";
    }

    if ("1".equals(text) || "true".equals(text) || "y".equals(text)
      || "yes".equals(text) || "t".equals(text)) {
      return "true";
    }

    throw new MigrationException("Value '" + value + "' cannot be converted to boolean");
  }

  private boolean numericBoolean(Number number) {
    if (number instanceof BigDecimal decimal) {
      return decimal.signum() != 0;
    }

    if (number instanceof BigInteger integer) {
      return integer.signum() != 0;
    }

    if (number instanceof Double || number instanceof Float) {
      double doubleValue = number.doubleValue();

      if (Double.isNaN(doubleValue)) {
        throw new MigrationException("NaN cannot be converted to boolean");
      }

      return doubleValue != 0.0d;
    }

    return number.longValue() != 0L;
  }

  private String readClob(Clob clob) {
    try {
      long length = clob.length();

      if (length > Integer.MAX_VALUE) {
        throw new MigrationException("CLOB larger than 2 GB is not supported");
      }

      return clob.getSubString(1, (int) length);
    } catch (Exception exception) {
      throw new MigrationException("Unable to read CLOB value", exception);
    }
  }

  private byte[] readBlob(Blob blob) {
    try {
      long length = blob.length();

      if (length > Integer.MAX_VALUE) {
        throw new MigrationException("BLOB larger than 2 GB is not supported");
      }

      return blob.getBytes(1, (int) length);
    } catch (Exception exception) {
      throw new MigrationException("Unable to read BLOB value", exception);
    }
  }

  private String readSqlXml(SQLXML sqlxml) {
    try {
      return sqlxml.getString();
    } catch (Exception exception) {
      throw new MigrationException("Unable to read SQLXML value", exception);
    }
  }

  private boolean isBoolean(String targetType) {
    return targetType.equals("bool") || targetType.equals("boolean");
  }

  private String quote(String value) {
    return "\"" + value.replace("\"", "\"\"") + "\"";
  }
}
