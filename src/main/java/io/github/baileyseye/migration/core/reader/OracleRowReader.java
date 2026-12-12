package io.github.baileyseye.migration.core.reader;

import io.github.baileyseye.migration.config.BargeMigrationProperties;
import io.github.baileyseye.migration.core.exception.MigrationConfigurationException;
import io.github.baileyseye.migration.core.exception.MigrationException;
import io.github.baileyseye.migration.core.exception.SourceAccessException;
import io.github.baileyseye.migration.core.util.ReflectionMethods;
import java.lang.reflect.Method;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.OptionalLong;
import java.util.function.Consumer;
import org.springframework.jdbc.core.JdbcTemplate;

/**
 * Streams Oracle rows through a forward-only, read-only cursor.
 *
 * <p>When a single numeric primary key is available the reader uses keyset pagination
 * ({@code WHERE key > ? ORDER BY key}); this allows the load to resume from {@code MAX(key)}.
 */
public class OracleRowReader implements RangeRowReader {

  private final JdbcTemplate jdbcTemplate;
  private final BargeMigrationProperties properties;

  public OracleRowReader(JdbcTemplate jdbcTemplate, BargeMigrationProperties properties) {
    this.jdbcTemplate = jdbcTemplate;
    this.properties = properties;
  }

  @Override
  public void forEachChunk(
    String table,
    List<String> columns,
    String keyColumn,
    Long afterKey,
    int chunkSize,
    Consumer<RowChunk> consumer) {
    if (columns.isEmpty()) {
      return;
    }

    int safeChunkSize = Math.max(chunkSize, 1);
    String sql = buildSql(table, columns, keyColumn, afterKey != null);
    int fetchSize = Math.max(properties.getFetchSize(), 1);
    List<Map<String, Object>> buffer = new ArrayList<>(safeChunkSize);
    long[] lastKey = {afterKey == null ? Long.MIN_VALUE : afterKey};

    try {
      jdbcTemplate.query(
        connection -> {
          PreparedStatement statement = connection.prepareStatement(
            sql, ResultSet.TYPE_FORWARD_ONLY, ResultSet.CONCUR_READ_ONLY);
          statement.setFetchSize(fetchSize);

          if (afterKey != null) {
            statement.setLong(1, afterKey);
          }

          return statement;
        },
        resultSet -> {
          Map<String, Object> row = readRow(resultSet, columns);
          buffer.add(row);

          if (keyColumn != null) {
            lastKey[0] = asLong(resultSet.getObject(keyColumn));
          }

          if (buffer.size() >= safeChunkSize) {
            consumer.accept(new RowChunk(List.copyOf(buffer), lastKey[0]));
            buffer.clear();
          }
        });

      if (!buffer.isEmpty()) {
        consumer.accept(new RowChunk(List.copyOf(buffer), lastKey[0]));
      }
    } catch (MigrationException exception) {
      throw exception;
    } catch (RuntimeException exception) {
      throw new SourceAccessException("Unable to read Oracle table '" + table + "'", exception);
    }
  }

  @Override
  public OptionalLong minKey(String table, String keyColumn) {
    String sql = "SELECT MIN(" + quote(keyColumn) + ") FROM " + qualifiedTable(table);

    try {
      Long min = jdbcTemplate.queryForObject(sql, Long.class);

      return min == null ? OptionalLong.empty() : OptionalLong.of(min);
    } catch (RuntimeException exception) {
      throw new SourceAccessException(
        "Unable to read MIN(" + keyColumn + ") of Oracle table '" + table + "'", exception);
    }
  }

  @Override
  public OptionalLong maxKey(String table, String keyColumn) {
    String sql = "SELECT MAX(" + quote(keyColumn) + ") FROM " + qualifiedTable(table);

    try {
      Long max = jdbcTemplate.queryForObject(sql, Long.class);

      return max == null ? OptionalLong.empty() : OptionalLong.of(max);
    } catch (RuntimeException exception) {
      throw new SourceAccessException(
        "Unable to read MAX(" + keyColumn + ") of Oracle table '" + table + "'", exception);
    }
  }

  @Override
  public List<Map<String, Object>> readPage(
    String table,
    List<String> columns,
    String keyColumn,
    long afterKey,
    long maxKeyInclusive,
    int limit) {
    return readPage(table, columns, keyColumn, Long.valueOf(afterKey), maxKeyInclusive, limit);
  }

  @Override
  public List<Map<String, Object>> readPage(
    String table,
    List<String> columns,
    String keyColumn,
    Long afterKey,
    long maxKeyInclusive,
    int limit) {
    if (columns.isEmpty()) {
      return List.of();
    }

    int safeLimit = Math.max(limit, 1);
    String selected = columns.stream()
      .map(this::quote)
      .reduce((left, right) -> left + ", " + right)
      .orElseThrow();
    String key = quote(keyColumn);
    String lowerBound = afterKey == null ? "" : key + " > ? AND ";
    String sql = "SELECT * FROM (SELECT " + selected + " FROM " + qualifiedTable(table)
      + " WHERE " + lowerBound + key + " <= ? ORDER BY " + key
      + ") WHERE ROWNUM <= ?";
    Object[] arguments = afterKey == null
      ? new Object[]{maxKeyInclusive, safeLimit}
      : new Object[]{afterKey, maxKeyInclusive, safeLimit};
    long maxPageBytes = properties.getMaxLobPageBytes();
    long[] pageBytes = {0};

    try {
      List<Map<String, Object>> rows = jdbcTemplate.query(
        sql, (resultSet, ignored) -> {
          Map<String, Object> row = readRow(resultSet, columns, true);

          if (maxPageBytes > 0) {
            pageBytes[0] += estimateRowBytes(row);

            if (pageBytes[0] > maxPageBytes) {
              throw new MigrationConfigurationException("Parallel range page of table '" + table
                + "' exceeds max-lob-page-bytes=" + maxPageBytes
                + "; reduce chunk-size or range-parallelism, or load this table as a single stream");
            }
          }

          return row;
        }, arguments);

      return rows == null ? new ArrayList<>() : rows;
    } catch (RuntimeException exception) {
      if (exception instanceof MigrationConfigurationException) {
        throw exception;
      }

      throw new SourceAccessException(
        "Unable to read Oracle table '" + table + "' inside a key range", exception);
    }
  }

  private long estimateRowBytes(Map<String, Object> row) {
    long bytes = 0;

    for (Object value : row.values()) {
      if (value instanceof byte[] binary) {
        bytes += binary.length;
      } else if (value instanceof CharSequence text) {
        bytes += (long) text.length() * 2;
      } else if (value != null) {
        bytes += 64;
      }
    }

    return bytes;
  }

  private Map<String, Object> readRow(ResultSet resultSet, List<String> columns) throws SQLException {
    return readRow(resultSet, columns, false);
  }

  private Map<String, Object> readRow(
    ResultSet resultSet,
    List<String> columns,
    boolean materializeLobs) throws SQLException {
    Map<String, Object> row = new LinkedHashMap<>(columns.size() * 2);
    Connection connection = resultSet.getStatement().getConnection();

    for (String column : columns) {
      Object value = normalizeOracleValue(resultSet.getObject(column), connection);
      row.put(column, materializeLobs ? materializeLob(value) : value);
    }

    return row;
  }

  private Object materializeLob(Object value) throws SQLException {
    if (value instanceof java.sql.Clob clob) {
      long length = clob.length();

      if (length > Integer.MAX_VALUE) {
        throw new MigrationException("CLOB larger than 2 GB is not supported");
      }

      return clob.getSubString(1, (int) length);
    }

    if (value instanceof java.sql.Blob blob) {
      long length = blob.length();

      if (length > Integer.MAX_VALUE) {
        throw new MigrationException("BLOB larger than 2 GB is not supported");
      }

      return blob.getBytes(1, (int) length);
    }

    if (value instanceof java.sql.SQLXML sqlxml) {
      return sqlxml.getString();
    }

    return value;
  }

  /**
   * The Oracle driver may return its own {@code oracle.sql.*} wrappers from
   * {@link ResultSet#getObject(String)}. They are not accepted by the PostgreSQL driver's
   * {@code setObject}, so they are converted to plain JDBC values here. Reflection keeps the
   * Oracle driver an optional dependency.
   */
  private Object normalizeOracleValue(Object value, Connection connection) {
    if (value == null) {
      return null;
    }

    String type = value.getClass().getName();

    if (!type.startsWith("oracle.sql.")) {
      return value;
    }

    return switch (type) {
      case "oracle.sql.TIMESTAMP", "oracle.sql.DATE" -> invoke(value, "timestampValue");
      case "oracle.sql.TIMESTAMPTZ" -> invoke(value, "offsetDateTimeValue");
      case "oracle.sql.TIMESTAMPLTZ" -> invoke(value, "offsetDateTimeValue",
        new Class<?>[]{Connection.class}, connection);
      case "oracle.sql.NUMBER" -> invoke(value, "bigDecimalValue");
      case "oracle.sql.ROWID" -> value.toString();
      default -> value;
    };
  }

  private Object invoke(Object value, String methodName) {
    return invoke(value, methodName, new Class<?>[0]);
  }

  private Object invoke(Object value, String methodName, Class<?>[] parameterTypes, Object... arguments) {
    Method method = ReflectionMethods.find(value.getClass(), methodName, parameterTypes);

    if (method == null) {
      throw new MigrationException("Unable to normalize Oracle value of type "
        + value.getClass().getName() + ": method " + methodName + " is not available");
    }

    try {
      return method.invoke(value, arguments);
    } catch (ReflectiveOperationException exception) {
      Throwable cause = exception.getCause() == null ? exception : exception.getCause();
      throw new MigrationException(
        "Unable to normalize Oracle value of type " + value.getClass().getName(), cause);
    }
  }

  private String buildSql(String table, List<String> columns, String keyColumn, boolean hasBound) {
    String selected = columns.stream()
      .map(this::quote)
      .reduce((left, right) -> left + ", " + right)
      .orElseThrow();

    StringBuilder sql = new StringBuilder("SELECT ")
      .append(selected)
      .append(" FROM ")
      .append(qualifiedTable(table));

    if (keyColumn != null && hasBound) {
      sql.append(" WHERE ").append(quote(keyColumn)).append(" > ?");
    }

    if (keyColumn != null) {
      sql.append(" ORDER BY ").append(quote(keyColumn));
    }

    return sql.toString();
  }

  private long asLong(Object value) {
    if (value == null) {
      throw new MigrationException("Keyset column returned NULL; resume requires a non-null primary key");
    }

    if (value instanceof Number number) {
      return number.longValue();
    }

    try {
      return Long.parseLong(value.toString());
    } catch (NumberFormatException exception) {
      throw new MigrationException("Keyset column is not numeric: " + value, exception);
    }
  }

  private String qualifiedTable(String table) {
    String schema = properties.getSource().getSchema();

    if (schema == null || schema.isBlank()) {
      schema = properties.getSource().getUsername();
    }

    if (schema == null || schema.isBlank()) {
      return quote(table);
    }

    return quote(schema.trim().toUpperCase(Locale.ROOT)) + "." + quote(table);
  }

  private String quote(String identifier) {
    return "\"" + identifier.replace("\"", "\"\"") + "\"";
  }
}
