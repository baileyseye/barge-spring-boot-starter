package io.github.baileyseye.migration.core.validate;

import io.github.baileyseye.migration.config.BargeMigrationProperties;
import io.github.baileyseye.migration.core.exception.SourceAccessException;
import io.github.baileyseye.migration.core.exception.TargetAccessException;
import io.github.baileyseye.migration.core.metadata.MetadataProvider;
import io.github.baileyseye.migration.core.model.ColumnMetadata;
import io.github.baileyseye.migration.core.model.ColumnPlan;
import io.github.baileyseye.migration.core.model.TablePlan;
import io.github.baileyseye.migration.core.util.JsonCanonicalizer;
import io.github.baileyseye.migration.core.util.ReflectionMethods;
import io.github.baileyseye.migration.core.util.TemporalValues;
import io.github.baileyseye.migration.core.writer.CopyValueFormatter;
import io.github.baileyseye.migration.core.writer.TargetWriter;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.OutputStreamWriter;
import java.io.Reader;
import java.io.Writer;
import java.lang.reflect.Method;
import java.math.BigDecimal;
import java.math.BigInteger;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.sql.Blob;
import java.sql.Clob;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.SQLXML;
import java.sql.Timestamp;
import java.sql.Types;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.OffsetDateTime;
import java.time.Period;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import org.springframework.jdbc.core.ConnectionCallback;
import org.springframework.jdbc.core.JdbcTemplate;

/**
 * Computes a full-table multiset checksum from source and target.
 *
 * <p>Each row is hashed independently over all planned columns. Per-row SHA-256 digests are summed
 * modulo 2^256, so the result is order-independent, works without a primary key and catches
 * duplicate, missing and reordered-value differences. The additive multiset hash is intended to
 * detect accidental corruption during migration; it is not a security primitive and must not be
 * used to authenticate data from an untrusted writer.
 */
public class TableChecksumReader {

  private static final BigInteger CHECKSUM_MODULUS = BigInteger.ONE.shiftLeft(256);
  private static final BigInteger CHECKSUM_MASK = CHECKSUM_MODULUS.subtract(BigInteger.ONE);
  private static final char[] HEX = "0123456789abcdef".toCharArray();

  private final JdbcTemplate sourceJdbcTemplate;
  private final JdbcTemplate targetJdbcTemplate;
  private final MetadataProvider metadataProvider;
  private final TargetWriter targetWriter;
  private final BargeMigrationProperties properties;
  private final CopyValueFormatter formatter;

  public TableChecksumReader(
    JdbcTemplate sourceJdbcTemplate,
    JdbcTemplate targetJdbcTemplate,
    MetadataProvider metadataProvider,
    TargetWriter targetWriter,
    BargeMigrationProperties properties,
    CopyValueFormatter formatter) {
    this.sourceJdbcTemplate = sourceJdbcTemplate;
    this.targetJdbcTemplate = targetJdbcTemplate;
    this.metadataProvider = metadataProvider;
    this.targetWriter = targetWriter;
    this.properties = properties;
    this.formatter = formatter;
  }

  public Result read(TablePlan plan) {
    List<ColumnSpec> specs = specs(plan);
    BigInteger source = checksum(sourceJdbcTemplate, plan.sourceTable(), specs, true);
    BigInteger target = checksum(targetJdbcTemplate, plan.targetTable(), specs, false);

    return new Result(plan.targetTable(), source, target);
  }

  private List<ColumnSpec> specs(TablePlan plan) {
    Map<String, ColumnMetadata> sourceColumns = byLowerName(metadataProvider.listColumns(plan.sourceTable()));
    Map<String, ColumnMetadata> targetColumns = byLowerName(targetWriter.listColumns(plan.targetTable()));
    List<ColumnSpec> specs = new ArrayList<>();

    for (ColumnPlan column : plan.validationColumns()) {
      ColumnMetadata source = sourceColumns.get(column.sourceColumn().toLowerCase(Locale.ROOT));
      ColumnMetadata target = targetColumns.get(column.targetColumn().toLowerCase(Locale.ROOT));

      if (source != null && target != null) {
        specs.add(new ColumnSpec(column.sourceColumn(), column.targetColumn(), source, target,
          kind(source, target)));
      }
    }

    return specs;
  }

  private BigInteger checksum(
    JdbcTemplate jdbcTemplate,
    String table,
    List<ColumnSpec> specs,
    boolean source) {
    String sql = "SELECT " + specs.stream()
      .map(spec -> quote(source ? spec.sourceColumn() : spec.targetColumn()))
      .reduce((left, right) -> left + ", " + right)
      .orElseThrow() + " FROM " + qualifiedTable(table, source);
    BigInteger[] sum = {BigInteger.ZERO};

    try {
      jdbcTemplate.execute((ConnectionCallback<Void>) connection -> {
        boolean autoCommit = connection.getAutoCommit();

        if (autoCommit) {
          connection.setAutoCommit(false);
        }

        try (PreparedStatement statement = connection.prepareStatement(sql)) {
          statement.setFetchSize(Math.max(properties.getFetchSize(), 1));

          try (ResultSet resultSet = statement.executeQuery()) {
            while (resultSet.next()) {
              try {
                sum[0] = sum[0].add(hashRow(resultSet, specs)).and(CHECKSUM_MASK);
              } catch (IOException exception) {
                throw new SQLException("Unable to hash row", exception);
              }
            }
          }
        } finally {
          if (autoCommit) {
            connection.rollback();
            connection.setAutoCommit(true);
          }
        }

        return null;
      });

      return sum[0];
    } catch (RuntimeException exception) {
      String message = "Unable to compute " + (source ? "Oracle source" : "PostgreSQL target")
        + " checksum for table '" + table + "'";

      if (source) {
        throw new SourceAccessException(message, exception);
      }

      throw new TargetAccessException(message, exception);
    }
  }

  private BigInteger hashRow(ResultSet resultSet, List<ColumnSpec> specs)
    throws SQLException, IOException {
    MessageDigest row = digest();
    Connection connection = resultSet.getStatement().getConnection();

    for (int index = 0; index < specs.size(); index++) {
      ColumnSpec spec = specs.get(index);
      Object value = resultSet.getObject(index + 1);

      if (value == null) {
        row.update((byte) 0);
        continue;
      }

      Object normalized = normalize(value, connection);

      switch (spec.kind()) {
        case TEXT -> {
          row.update((byte) 2);
          row.update(textDigest(trimChar(normalized, spec)));
        }
        case BINARY -> {
          row.update((byte) 3);
          row.update(binaryDigest(normalized));
        }
        default -> updateBytes(row, scalar(normalized, spec));
      }
    }

    return new BigInteger(1, row.digest());
  }

  private void updateBytes(MessageDigest digest, byte[] value) {
    digest.update((byte) 1);
    digest.update(intBytes(value.length));
    digest.update(value);
  }

  private byte[] scalar(Object value, ColumnSpec spec) throws SQLException, IOException {
    if (spec.kind() == FieldKind.JSON) {
      return JsonCanonicalizer.canonicalize(jsonText(value))
        .getBytes(StandardCharsets.UTF_8);
    }

    if (spec.kind() == FieldKind.NUMERIC) {
      return new BigDecimal(value.toString()).stripTrailingZeros().toPlainString()
        .getBytes(StandardCharsets.UTF_8);
    }

    if (spec.kind() == FieldKind.DATE) {
      LocalDateTime dateTime = dateTime(value);
      String text = dateTime != null
        ? dateTime.toLocalDate().toString()
        : formatter.format(value, spec.target().typeName());

      return text.getBytes(StandardCharsets.UTF_8);
    }

    if (spec.kind() == FieldKind.TIMESTAMP_TZ) {
      Instant instant = instant(value);
      String text = instant != null
        ? TemporalValues.roundToMicros(instant).toString()
        : formatter.format(value, spec.target().typeName());

      return text.getBytes(StandardCharsets.UTF_8);
    }

    if (spec.kind() == FieldKind.INTERVAL_DS) {
      Duration duration = duration(value);
      String text = duration != null
        ? duration.toString()
        : formatter.format(value, spec.target().typeName());

      return text.getBytes(StandardCharsets.UTF_8);
    }

    if (spec.kind() == FieldKind.INTERVAL_YM) {
      Period period = period(value);
      String text = period != null
        ? period.toString()
        : formatter.format(value, spec.target().typeName());

      return text.getBytes(StandardCharsets.UTF_8);
    }

    if (spec.kind() == FieldKind.TIMESTAMP) {
      LocalDateTime dateTime = dateTime(value);
      String text = dateTime != null
        ? TemporalValues.roundToMicros(dateTime).toString()
        : formatter.format(value, spec.target().typeName());

      return text.getBytes(StandardCharsets.UTF_8);
    }

    if (spec.kind() == FieldKind.TIME) {
      LocalTime time = time(value);
      String text = time != null
        ? time.toString()
        : formatter.format(value, spec.target().typeName());

      return text.getBytes(StandardCharsets.UTF_8);
    }

    return formatter.format(value, spec.target().typeName()).getBytes(StandardCharsets.UTF_8);
  }

  private Object trimChar(Object value, ColumnSpec spec) {
    if (!isChar(spec.target())) {
      return value;
    }

    if (value instanceof Clob || value instanceof SQLXML || value instanceof byte[]) {
      return value;
    }

    return stripTrailingSpaces(String.valueOf(value));
  }

  private String stripTrailingSpaces(String value) {
    int end = value.length();

    while (end > 0 && value.charAt(end - 1) == ' ') {
      end--;
    }

    return value.substring(0, end);
  }

  private String jsonText(Object value) throws SQLException, IOException {
    if (value instanceof Clob clob) {
      StringBuilder text = new StringBuilder();

      try (Reader reader = clob.getCharacterStream()) {
        char[] buffer = new char[8192];
        int count;

        while ((count = reader.read(buffer)) != -1) {
          text.append(buffer, 0, count);
        }
      }

      return text.toString();
    }

    if (value instanceof SQLXML sqlxml) {
      return sqlxml.getString();
    }

    if (value instanceof byte[] bytes) {
      return new String(bytes, StandardCharsets.UTF_8);
    }

    return value.toString();
  }

  private boolean isChar(ColumnMetadata column) {
    return column.jdbcType() == java.sql.Types.CHAR
      || column.jdbcType() == java.sql.Types.NCHAR;
  }

  private boolean isJsonColumn(ColumnMetadata column) {
    String typeName = column.typeName() == null
      ? ""
      : column.typeName().trim().toLowerCase(Locale.ROOT);

    return typeName.equals("json") || typeName.equals("jsonb");
  }

  private byte[] textDigest(Object value) throws SQLException, IOException {
    MessageDigest digest = digest();

    try (DigestSink sink = new DigestSink(digest)) {
      if (value instanceof Clob clob) {
        try (Reader reader = clob.getCharacterStream()) {
          char[] buffer = new char[8192];
          int count;

          try (Writer writer = new OutputStreamWriter(sink, StandardCharsets.UTF_8)) {
            while ((count = reader.read(buffer)) != -1) {
              writer.write(buffer, 0, count);
            }
          }
        }
      } else if (value instanceof Blob blob) {
        writeHex(sink, blob.getBinaryStream());
      } else if (value instanceof byte[] bytes) {
        writeHex(sink, new ByteArrayInputStream(bytes));
      } else if (value instanceof SQLXML sqlxml) {
        sink.write(sqlxml.getString().getBytes(StandardCharsets.UTF_8));
      } else {
        sink.write(String.valueOf(value).getBytes(StandardCharsets.UTF_8));
      }
    }

    return digest.digest();
  }

  private void writeHex(OutputStream sink, InputStream input) throws IOException {
    try (InputStream stream = input) {
      sink.write('\\');
      sink.write('x');
      byte[] buffer = new byte[8192];
      int count;

      while ((count = stream.read(buffer)) != -1) {
        for (int index = 0; index < count; index++) {
          int value = buffer[index] & 0xFF;
          sink.write(HEX[value >>> 4]);
          sink.write(HEX[value & 0x0F]);
        }
      }
    }
  }

  private byte[] binaryDigest(Object value) throws SQLException, IOException {
    MessageDigest digest = digest();

    if (value instanceof Blob blob) {
      try (InputStream input = blob.getBinaryStream()) {
        byte[] buffer = new byte[8192];
        int count;

        while ((count = input.read(buffer)) != -1) {
          digest.update(buffer, 0, count);
        }
      }
    } else if (value instanceof byte[] bytes) {
      digest.update(bytes);
    } else {
      digest.update(value.toString().getBytes(StandardCharsets.UTF_8));
    }

    return digest.digest();
  }

  private LocalDateTime dateTime(Object value) {
    if (value instanceof Timestamp timestamp) {
      return timestamp.toLocalDateTime();
    }

    if (value instanceof java.sql.Date date) {
      return date.toLocalDate().atStartOfDay();
    }

    if (value instanceof LocalDateTime dateTime) {
      return dateTime;
    }

    if (value instanceof OffsetDateTime dateTime) {
      return dateTime.withOffsetSameInstant(ZoneOffset.UTC).toLocalDateTime();
    }

    return null;
  }

  private Instant instant(Object value) {
    if (value instanceof OffsetDateTime dateTime) {
      return dateTime.toInstant();
    }

    if (value instanceof Timestamp timestamp) {
      return timestamp.toInstant();
    }

    if (value instanceof java.util.Date date) {
      return date.toInstant();
    }

    if (value instanceof LocalDateTime dateTime) {
      return dateTime.toInstant(ZoneOffset.UTC);
    }

    return null;
  }

  private Duration duration(Object value) {
    if (value instanceof Duration duration) {
      return duration;
    }

    if (value instanceof java.util.Date || value instanceof OffsetDateTime) {
      return null;
    }

    String type = value.getClass().getName();

    if (type.equals("oracle.sql.INTERVALDS")) {
      Object duration = invokeOrNull(value, "getDuration");

      return duration instanceof Duration result ? result : null;
    }

    if (type.equals("org.postgresql.util.PGInterval")) {
      Object days = invokeOrNull(value, "getDays");
      Object hours = invokeOrNull(value, "getHours");
      Object minutes = invokeOrNull(value, "getMinutes");
      Object seconds = invokeOrNull(value, "getWholeSeconds");
      Object micros = invokeOrNull(value, "getMicroSeconds");

      if (days == null || hours == null || minutes == null || seconds == null || micros == null) {
        return null;
      }

      return Duration.ofDays((int) days).plusHours((int) hours).plusMinutes((int) minutes)
        .plusSeconds((int) seconds).plusNanos((int) micros * 1_000L);
    }

    return null;
  }

  private Period period(Object value) {
    if (value instanceof Period period) {
      return period;
    }

    String type = value.getClass().getName();

    if (type.equals("oracle.sql.INTERVALYM")) {
      Object period = invokeOrNull(value, "getPeriod");

      return period instanceof Period result ? result : null;
    }

    if (type.equals("org.postgresql.util.PGInterval")) {
      Object years = invokeOrNull(value, "getYears");
      Object months = invokeOrNull(value, "getMonths");

      if (years == null || months == null) {
        return null;
      }

      return Period.of((int) years, (int) months, 0);
    }

    return null;
  }

  private LocalTime time(Object value) {
    if (value instanceof java.sql.Time time) {
      return time.toLocalTime();
    }

    if (value instanceof Timestamp timestamp) {
      return timestamp.toLocalDateTime().toLocalTime();
    }

    if (value instanceof LocalTime time) {
      return time;
    }

    return null;
  }

  private Object normalize(Object value, Connection connection) {
    String type = value.getClass().getName();

    if (type.equals("oracle.sql.TIMESTAMP") || type.equals("oracle.sql.DATE")) {
      return invoke(value, "timestampValue");
    }

    if (type.equals("oracle.sql.TIMESTAMPTZ")) {
      return invoke(value, "offsetDateTimeValue");
    }

    if (type.equals("oracle.sql.TIMESTAMPLTZ")) {
      return invoke(value, "offsetDateTimeValue", new Class<?>[]{Connection.class}, connection);
    }

    if (type.equals("oracle.sql.NUMBER")) {
      return invoke(value, "bigDecimalValue");
    }

    return value;
  }

  private Object invoke(Object value, String methodName) {
    return invoke(value, methodName, new Class<?>[0]);
  }

  private Object invoke(Object value, String methodName, Class<?>[] parameterTypes, Object... arguments) {
    Method method = ReflectionMethods.find(value.getClass(), methodName, parameterTypes);

    if (method == null) {
      return value;
    }

    try {
      return method.invoke(value, arguments);
    } catch (ReflectiveOperationException exception) {
      return value;
    }
  }

  private Object invokeOrNull(Object value, String methodName) {
    Method method = ReflectionMethods.find(value.getClass(), methodName);

    if (method == null) {
      return null;
    }

    try {
      return method.invoke(value);
    } catch (ReflectiveOperationException exception) {
      return null;
    }
  }

  private FieldKind kind(ColumnMetadata source, ColumnMetadata target) {
    String sourceType = source.typeName() == null ? "" : source.typeName().toUpperCase(Locale.ROOT);

    if (sourceType.startsWith("INTERVAL")) {
      return sourceType.contains("YEAR") ? FieldKind.INTERVAL_YM : FieldKind.INTERVAL_DS;
    }

    if (isJsonColumn(target)) {
      return FieldKind.JSON;
    }

    if (isTimestampWithTimeZone(target)) {
      return FieldKind.TIMESTAMP_TZ;
    }

    return switch (target.jdbcType()) {
      case java.sql.Types.NUMERIC, java.sql.Types.DECIMAL, java.sql.Types.TINYINT,
        java.sql.Types.SMALLINT, java.sql.Types.INTEGER, java.sql.Types.BIGINT -> FieldKind.NUMERIC;
      case java.sql.Types.BOOLEAN -> FieldKind.BOOLEAN;
      case java.sql.Types.BIT -> isBoolean(target) ? FieldKind.BOOLEAN : FieldKind.OTHER;
      case java.sql.Types.DATE -> FieldKind.DATE;
      case java.sql.Types.TIMESTAMP -> FieldKind.TIMESTAMP;
      case java.sql.Types.TIMESTAMP_WITH_TIMEZONE -> FieldKind.TIMESTAMP_TZ;
      case java.sql.Types.TIME, java.sql.Types.TIME_WITH_TIMEZONE -> FieldKind.TIME;
      case java.sql.Types.CHAR, java.sql.Types.VARCHAR, java.sql.Types.LONGVARCHAR,
        java.sql.Types.NCHAR, java.sql.Types.NVARCHAR, java.sql.Types.LONGNVARCHAR,
        java.sql.Types.CLOB, java.sql.Types.NCLOB, java.sql.Types.SQLXML -> FieldKind.TEXT;
      case java.sql.Types.BINARY, java.sql.Types.VARBINARY, java.sql.Types.LONGVARBINARY,
        java.sql.Types.BLOB -> FieldKind.BINARY;
      default -> FieldKind.OTHER;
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

  private boolean isTimestampWithTimeZone(ColumnMetadata column) {
    if (column.jdbcType() == java.sql.Types.TIMESTAMP_WITH_TIMEZONE) {
      return true;
    }

    String typeName = column.typeName() == null ? "" : column.typeName().toLowerCase(Locale.ROOT);

    return typeName.equals("timestamptz") || typeName.contains("with time zone");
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

    String schema = source ? configured.trim().toUpperCase(Locale.ROOT) : configured.trim();

    return quote(schema) + "." + quote(table);
  }

  private String quote(String identifier) {
    return "\"" + identifier.replace("\"", "\"\"") + "\"";
  }

  private byte[] intBytes(int value) {
    return new byte[]{
      (byte) (value >>> 24), (byte) (value >>> 16), (byte) (value >>> 8), (byte) value
    };
  }

  private MessageDigest digest() {
    try {
      return MessageDigest.getInstance("SHA-256");
    } catch (NoSuchAlgorithmException exception) {
      throw new IllegalStateException("SHA-256 is not available", exception);
    }
  }

  public record Result(String table, BigInteger sourceChecksum, BigInteger targetChecksum) {
  }

  private record ColumnSpec(
    String sourceColumn,
    String targetColumn,
    ColumnMetadata source,
    ColumnMetadata target,
    FieldKind kind) {
  }

  private enum FieldKind {
    NUMERIC,
    BOOLEAN,
    DATE,
    TIMESTAMP,
    TIMESTAMP_TZ,
    INTERVAL_DS,
    INTERVAL_YM,
    TIME,
    TEXT,
    BINARY,
    JSON,
    OTHER
  }

  private static final class DigestSink extends OutputStream {

    private final MessageDigest digest;

    private DigestSink(MessageDigest digest) {
      this.digest = digest;
    }

    @Override
    public void write(int value) {
      digest.update((byte) value);
    }

    @Override
    public void write(byte[] buffer, int offset, int length) {
      digest.update(buffer, offset, length);
    }
  }
}
