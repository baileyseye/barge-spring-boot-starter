package io.eyesyes.migration.core.reader;

import io.eyesyes.migration.config.EyesYesMigrationProperties;
import io.eyesyes.migration.core.exception.MigrationException;
import io.eyesyes.migration.core.exception.SourceAccessException;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.Consumer;
import org.springframework.jdbc.core.JdbcTemplate;

/**
 * Streams Oracle rows through a forward-only, read-only cursor.
 *
 * <p>When a single numeric primary key is available the reader uses keyset pagination
 * ({@code WHERE key > ? ORDER BY key}); this allows the load to resume from {@code MAX(key)}.
 */
public class OracleRowReader implements RowReader {

  private final JdbcTemplate jdbcTemplate;
  private final EyesYesMigrationProperties properties;

  public OracleRowReader(JdbcTemplate jdbcTemplate, EyesYesMigrationProperties properties) {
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
    Consumer<RowChunk> consumer
  ) {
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

  private Map<String, Object> readRow(ResultSet resultSet, List<String> columns) throws SQLException {
    Map<String, Object> row = new LinkedHashMap<>(columns.size() * 2);

    for (String column : columns) {
      row.put(column, resultSet.getObject(column));
    }

    return row;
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
