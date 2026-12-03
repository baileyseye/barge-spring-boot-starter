package io.github.baileyseye.migration.core.writer;

import io.github.baileyseye.migration.config.BargeMigrationProperties;
import io.github.baileyseye.migration.core.exception.MigrationConfigurationException;
import io.github.baileyseye.migration.core.exception.MigrationConflictException;
import io.github.baileyseye.migration.core.exception.MigrationException;
import io.github.baileyseye.migration.core.exception.TargetAccessException;
import io.github.baileyseye.migration.core.metadata.JdbcTableMetadataReader;
import io.github.baileyseye.migration.core.model.ColumnMetadata;
import io.github.baileyseye.migration.core.model.ColumnPlan;
import io.github.baileyseye.migration.core.model.PrimaryKeyMetadata;
import io.github.baileyseye.migration.core.model.TablePlan;
import java.io.IOException;
import java.io.Reader;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import javax.sql.DataSource;
import org.springframework.dao.DataAccessException;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.ConnectionCallback;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/**
 * Default PostgreSQL target writer.
 *
 * <p>Initial loads use PostgreSQL {@code COPY} when the PostgreSQL JDBC driver is present; otherwise
 * the writer transparently falls back to JDBC batch inserts.
 */
public class PostgresTargetWriter implements TargetWriter {

  private static final Pattern IDENTIFIER = Pattern.compile("[A-Za-z_][A-Za-z0-9_$]*");

  private final DataSource dataSource;
  private final JdbcTemplate jdbcTemplate;
  private final BargeMigrationProperties properties;
  private final CopyValueFormatter formatter;

  public PostgresTargetWriter(
    DataSource dataSource,
    JdbcTemplate jdbcTemplate,
    BargeMigrationProperties properties,
    CopyValueFormatter formatter) {
    this.dataSource = dataSource;
    this.jdbcTemplate = jdbcTemplate;
    this.properties = properties;
    this.formatter = formatter;
  }

  @Override
  public List<String> listTables() {
    try (Connection connection = dataSource.getConnection()) {
      return JdbcTableMetadataReader.readTableNames(connection, currentSchema(connection), "%");
    } catch (SQLException exception) {
      throw new TargetAccessException("Unable to list PostgreSQL tables", exception);
    }
  }

  @Override
  public List<ColumnMetadata> listColumns(String table) {
    try (Connection connection = dataSource.getConnection()) {
      return JdbcTableMetadataReader.readColumns(connection, currentSchema(connection), resolveTable(connection, table));
    } catch (SQLException exception) {
      throw new TargetAccessException("Unable to read PostgreSQL columns of table '" + table + "'", exception);
    }
  }

  @Override
  public Optional<PrimaryKeyMetadata> primaryKey(String table) {
    try (Connection connection = dataSource.getConnection()) {
      return JdbcTableMetadataReader.readPrimaryKey(connection, currentSchema(connection), resolveTable(connection, table));
    } catch (SQLException exception) {
      throw new TargetAccessException("Unable to read the PostgreSQL primary key of table '" + table + "'", exception);
    }
  }

  @Override
  public List<String> referencedTables(String table) {
    try (Connection connection = dataSource.getConnection()) {
      return JdbcTableMetadataReader.readReferencedTables(connection, currentSchema(connection), resolveTable(connection, table));
    } catch (SQLException exception) {
      throw new TargetAccessException("Unable to read PostgreSQL foreign keys of table '" + table + "'", exception);
    }
  }

  @Override
  public long countRows(String table) {
    try {
      Long count = jdbcTemplate.queryForObject("SELECT COUNT(*) FROM " + qualifiedTable(table), Long.class);

      return count == null ? 0 : count;
    } catch (DataAccessException exception) {
      throw new TargetAccessException("Unable to count PostgreSQL rows of table '" + table + "'", exception);
    }
  }

  @Override
  public boolean isEmpty(String table) {
    try {
      Boolean exists = jdbcTemplate.queryForObject(
        "SELECT EXISTS (SELECT 1 FROM " + qualifiedTable(table) + ")", Boolean.class);

      return !Boolean.TRUE.equals(exists);
    } catch (DataAccessException exception) {
      throw new TargetAccessException("Unable to check PostgreSQL table '" + table + "'", exception);
    }
  }

  @Override
  public long maxKey(String table, String column) {
    String columnName = identifier(column);

    try {
      Long max = jdbcTemplate.queryForObject(
        "SELECT MAX(" + quote(columnName) + ") FROM " + qualifiedTable(table), Long.class);

      return max == null ? Long.MIN_VALUE : max;
    } catch (DataAccessException exception) {
      throw new TargetAccessException("Unable to read MAX(" + column + ") from table '" + table + "'", exception);
    }
  }

  @Override
  public boolean supportsRangeResume() {
    return true;
  }

  @Override
  public long maxKeyBetween(String table, String column, long from, long to) {
    String columnName = identifier(column);

    try {
      Long max = jdbcTemplate.queryForObject(
        "SELECT MAX(" + quote(columnName) + ") FROM " + qualifiedTable(table)
          + " WHERE " + quote(columnName) + " BETWEEN ? AND ?",
        Long.class, from, to);

      return max == null ? Long.MIN_VALUE : max;
    } catch (DataAccessException exception) {
      throw new TargetAccessException("Unable to read MAX(" + column + ") from table '" + table
        + "' inside a range", exception);
    }
  }

  @Override
  public void vacuum(String table) {
    if (TransactionSynchronizationManager.isActualTransactionActive()) {
      throw new MigrationConfigurationException("VACUUM must run outside a transaction. "
        + "Call MigrationRunner outside @Transactional boundaries or disable vacuum-after-load.");
    }

    try {
      jdbcTemplate.execute("VACUUM (ANALYZE) " + qualifiedTable(table));
    } catch (DataAccessException exception) {
      throw new TargetAccessException("Unable to VACUUM PostgreSQL table '" + table + "'", exception);
    }
  }

  @Override
  public Map<String, Long> sequenceLastValues(String table) {
    String schemaFilter = schemaOrNull();

    List<SequenceColumn> columns = jdbcTemplate.query(
      "SELECT column_name, is_identity"
        + " FROM information_schema.columns"
        + " WHERE table_schema = COALESCE(?, current_schema()) AND table_name = ?"
        + " AND (is_identity = 'YES' OR column_default LIKE 'nextval(%')"
        + " ORDER BY ordinal_position",
      (resultSet, rowNumber) -> new SequenceColumn(
        resultSet.getString("column_name"),
        "YES".equalsIgnoreCase(resultSet.getString("is_identity"))),
      schemaFilter, table.toLowerCase(Locale.ROOT));

    Map<String, Long> values = new LinkedHashMap<>();

    for (SequenceColumn column : columns) {
      String sequence = serialSequence(table, column.columnName());

      if (sequence == null || sequence.isBlank()) {
        continue;
      }

      try {
        Long lastValue = jdbcTemplate.queryForObject(
          "SELECT last_value FROM " + sequence, Long.class);

        if (lastValue != null) {
          values.put(column.columnName().toLowerCase(Locale.ROOT), lastValue);
        }
      } catch (DataAccessException exception) {
        throw new TargetAccessException("Unable to read the sequence last_value for table '"
          + table + "' column '" + column.columnName() + "'", exception);
      }
    }

    return values;
  }

  private String serialSequence(String table, String column) {
    String schemaFilter = schemaOrNull();
    String tableName = schemaFilter == null ? table.toLowerCase(Locale.ROOT)
      : schemaFilter + "." + table.toLowerCase(Locale.ROOT);

    try {
      return jdbcTemplate.queryForObject(
        "SELECT pg_get_serial_sequence(?, ?)", String.class, tableName, column);
    } catch (DataAccessException exception) {
      throw new TargetAccessException("Unable to resolve the sequence of table '" + table
        + "' column '" + column + "'", exception);
    }
  }

  @Override
  public void truncate(List<String> tables) {
    if (tables.isEmpty()) {
      return;
    }

    String list = tables.stream().map(this::qualifiedTable).collect(Collectors.joining(", "));

    try {
      jdbcTemplate.execute("TRUNCATE TABLE " + list + " RESTART IDENTITY");
    } catch (DataAccessException exception) {
      throw new TargetAccessException("Unable to truncate PostgreSQL tables " + tables
        + ". Check foreign keys or migrate referencing tables together.", exception);
    }
  }

  @Override
  public long write(TablePlan plan, List<Map<String, Object>> rows) {
    if (rows.isEmpty()) {
      return 0;
    }

    Long copied = copy(plan, rows);

    if (copied != null) {
      return copied;
    }

    return batchInsert(plan, rows);
  }

  @Override
  public void restartSequences(String table) {
    String schemaFilter = schemaOrNull();

    List<SequenceColumn> columns = jdbcTemplate.query(
      "SELECT column_name, is_identity"
        + " FROM information_schema.columns"
        + " WHERE table_schema = COALESCE(?, current_schema()) AND table_name = ?"
        + " AND (is_identity = 'YES' OR column_default LIKE 'nextval(%')"
        + " ORDER BY ordinal_position",
      (resultSet, rowNumber) -> new SequenceColumn(
        resultSet.getString("column_name"),
        "YES".equalsIgnoreCase(resultSet.getString("is_identity"))),
      schemaFilter, table.toLowerCase(Locale.ROOT));

    for (SequenceColumn column : columns) {
      long max = maxKey(table, column.columnName());
      long next = max == Long.MIN_VALUE ? 1 : max + 1;

      if (column.identity()) {
        jdbcTemplate.execute("ALTER TABLE " + qualifiedTable(table)
          + " ALTER COLUMN " + quote(column.columnName()) + " RESTART WITH " + next);
        continue;
      }

      String sequence = serialSequence(table, column.columnName());

      if (sequence == null) {
        continue;
      }

      jdbcTemplate.queryForObject("SELECT setval(?::regclass, ?, false)", Long.class, sequence, next);
    }
  }

  @Override
  public void analyze(String table) {
    try {
      jdbcTemplate.execute("ANALYZE " + qualifiedTable(table));
    } catch (DataAccessException exception) {
      throw new TargetAccessException("Unable to ANALYZE PostgreSQL table '" + table + "'", exception);
    }
  }

  @Override
  public AdvisoryLock tryLock(long key) {
    Connection connection = null;

    try {
      connection = dataSource.getConnection();
      connection.setAutoCommit(true);

      try (PreparedStatement statement = connection.prepareStatement("SELECT pg_try_advisory_lock(?)")) {
        statement.setLong(1, key);

        try (ResultSet resultSet = statement.executeQuery()) {
          if (!resultSet.next() || !resultSet.getBoolean(1)) {
            connection.close();

            return null;
          }
        }
      }

      Connection lockedConnection = connection;

      return () -> unlock(lockedConnection, key);
    } catch (SQLException exception) {
      closeQuietly(connection);
      throw new TargetAccessException("Unable to acquire a PostgreSQL advisory lock", exception);
    }
  }

  private void unlock(Connection connection, long key) {
    try {
      try (PreparedStatement statement = connection.prepareStatement("SELECT pg_advisory_unlock(?)")) {
        statement.setLong(1, key);
        statement.execute();
      }
    } catch (SQLException ignored) {
      // The lock is released automatically when the connection closes.
    } finally {
      closeQuietly(connection);
    }
  }

  private long batchInsert(TablePlan plan, List<Map<String, Object>> rows) {
    String columns = plan.columns().stream()
      .map(column -> quote(column.targetColumn()))
      .collect(Collectors.joining(", "));
    String placeholders = plan.columns().stream().map(ignored -> "?")
      .collect(Collectors.joining(", "));
    String sql = "INSERT INTO " + qualifiedTable(plan.targetTable())
      + " (" + columns + ") VALUES (" + placeholders + ")";

    try {
      jdbcTemplate.batchUpdate(sql, rows, Math.max(rows.size(), 1), (statement, row) -> {
        for (int index = 0; index < plan.columns().size(); index++) {
          ColumnPlan column = plan.columns().get(index);
          statement.setObject(index + 1,
            formatter.toJdbcValue(value(row, column.sourceColumn()), column.targetTypeName()));
        }
      });

      return rows.size();
    } catch (DataIntegrityViolationException exception) {
      throw new MigrationConflictException("Insert into '" + plan.targetTable()
        + "' violates a constraint", exception);
    } catch (DataAccessException exception) {
      throw new TargetAccessException("Unable to insert into PostgreSQL table '"
        + plan.targetTable() + "'", exception);
    }
  }

  private Long copy(TablePlan plan, List<Map<String, Object>> rows) {
    String columns = plan.columns().stream()
      .map(column -> quote(column.targetColumn()))
      .collect(Collectors.joining(", "));
    String sql = "COPY " + qualifiedTable(plan.targetTable()) + " (" + columns + ")"
      + " FROM STDIN WITH (FORMAT csv, NULL '')";

    try {
      Long copied = jdbcTemplate.execute(
        (ConnectionCallback<Long>) connection -> copyIn(connection, sql, plan, rows));

      if (copied == null) {
        return null;
      }

      return copied;
    } catch (DataIntegrityViolationException exception) {
      throw new MigrationConflictException("COPY into '" + plan.targetTable()
        + "' violates a constraint", exception);
    } catch (DataAccessException exception) {
      throw new TargetAccessException("Unable to COPY into PostgreSQL table '"
        + plan.targetTable() + "'", exception);
    }
  }

  private Long copyIn(
    Connection connection,
    String sql,
    TablePlan plan,
    List<Map<String, Object>> rows) throws SQLException {
    Class<?> pgConnectionType;

    try {
      pgConnectionType = Class.forName("org.postgresql.PGConnection");
    } catch (ClassNotFoundException exception) {
      return null;
    }

    Object pgConnection;

    try {
      pgConnection = connection.unwrap(pgConnectionType);
    } catch (SQLException exception) {
      return null;
    }

    try {
      Object copyApi = pgConnectionType.getMethod("getCopyAPI").invoke(pgConnection);
      Method copyIn = copyApi.getClass().getMethod("copyIn", String.class, Reader.class);

      try (CsvCopyReader reader = new CsvCopyReader(plan, rows, formatter)) {
        Object result = copyIn.invoke(copyApi, sql, reader);

        return ((Number) result).longValue();
      } catch (IOException exception) {
        throw new SQLException("PostgreSQL COPY failed while streaming source values", exception);
      }
    } catch (InvocationTargetException exception) {
      Throwable cause = exception.getCause();

      if (cause instanceof SQLException sqlException) {
        throw sqlException;
      }

      if (cause instanceof IOException ioException) {
        throw new SQLException("PostgreSQL COPY failed while streaming source values", ioException);
      }

      if (cause instanceof RuntimeException runtimeException) {
        throw runtimeException;
      }

      throw new SQLException("PostgreSQL COPY failed", cause);
    } catch (ReflectiveOperationException exception) {
      throw new SQLException("PostgreSQL COPY failed", exception);
    }
  }

  private Object value(Map<String, Object> row, String column) {
    Object direct = row.get(column);

    if (direct != null || row.containsKey(column)) {
      return direct;
    }

    return row.entrySet().stream()
      .filter(entry -> entry.getKey().equalsIgnoreCase(column))
      .map(Map.Entry::getValue)
      .findFirst()
      .orElse(null);
  }

  private String resolveTable(Connection connection, String table) throws SQLException {
    String candidate = identifier(table);

    return listTables(connection).stream()
      .filter(name -> name.equalsIgnoreCase(candidate))
      .findFirst()
      .orElseThrow(() -> new TargetAccessException(
        "PostgreSQL target table '" + table + "' does not exist"));
  }

  private List<String> listTables(Connection connection) throws SQLException {
    return JdbcTableMetadataReader.readTableNames(connection, currentSchema(connection), "%");
  }

  private String currentSchema(Connection connection) throws SQLException {
    String configured = properties.getTarget().getSchema();

    if (configured != null && !configured.isBlank()) {
      return configured.trim();
    }

    String current = connection.getSchema();

    return current == null || current.isBlank() ? null : current;
  }

  private String schemaOrNull() {
    String schema = properties.getTarget().getSchema();

    return schema == null || schema.isBlank() ? null : schema.trim();
  }

  private String qualifiedTable(String table) {
    String tableName = identifier(table);
    String schema = properties.getTarget().getSchema();

    if (schema == null || schema.isBlank()) {
      return quote(tableName);
    }

    return quote(identifier(schema)) + "." + quote(tableName);
  }

  private String identifier(String value) {
    if (value == null || !IDENTIFIER.matcher(value).matches()) {
      throw new MigrationException("Invalid table or column identifier: " + value);
    }

    return value;
  }

  private String quote(String identifier) {
    return "\"" + identifier.replace("\"", "\"\"") + "\"";
  }

  private void closeQuietly(Connection connection) {
    if (connection == null) {
      return;
    }

    try {
      connection.close();
    } catch (SQLException ignored) {
      // Nothing useful to do here.
    }
  }

  private record SequenceColumn(String columnName, boolean identity) {
  }
}
