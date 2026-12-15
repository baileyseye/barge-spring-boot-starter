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
import io.github.baileyseye.migration.core.util.ReflectionMethods;
import java.io.IOException;
import java.io.Reader;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.math.BigInteger;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalLong;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import javax.sql.DataSource;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataAccessException;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.BatchPreparedStatementSetter;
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

  private static final Logger log = LoggerFactory.getLogger(PostgresTargetWriter.class);
  private static final Pattern IDENTIFIER = Pattern.compile("[A-Za-z_][A-Za-z0-9_$]*");
  private static final String PG_CONNECTION_CLASS = "org.postgresql.PGConnection";
  private static final long LOCK_VERIFY_INTERVAL_NANOS = TimeUnit.SECONDS.toNanos(5);

  private final DataSource dataSource;
  private final JdbcTemplate jdbcTemplate;
  private final BargeMigrationProperties properties;
  private final CopyValueFormatter formatter;
  private final Map<String, String> resolvedTables = new ConcurrentHashMap<>();
  private volatile boolean sharedTargetPoolWarningLogged;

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
      // The writer bean can outlive one migration; refresh the name cache per planning call.
      resolvedTables.clear();

      return loadTableNames(connection);
    } catch (SQLException exception) {
      throw new TargetAccessException("Unable to list PostgreSQL tables", exception);
    }
  }

  @Override
  public List<ColumnMetadata> listColumns(String table) {
    try (Connection connection = dataSource.getConnection()) {
      return JdbcTableMetadataReader.readColumns(
        connection, currentSchema(connection), resolveTable(connection, table), false);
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
  public OptionalLong maxKey(String table, String column) {
    String columnName = identifier(column);

    try {
      Long max = jdbcTemplate.queryForObject(
        "SELECT MAX(" + quote(columnName) + ") FROM " + qualifiedTable(table), Long.class);

      return max == null ? OptionalLong.empty() : OptionalLong.of(max);
    } catch (DataAccessException exception) {
      throw new TargetAccessException("Unable to read MAX(" + column + ") from table '" + table + "'", exception);
    }
  }

  @Override
  public boolean supportsRangeResume() {
    return true;
  }

  @Override
  public OptionalLong maxKeyBetween(String table, String column, long from, long to) {
    String columnName = identifier(column);

    try {
      Long max = jdbcTemplate.queryForObject(
        "SELECT MAX(" + quote(columnName) + ") FROM " + qualifiedTable(table)
          + " WHERE " + quote(columnName) + " BETWEEN ? AND ?",
        Long.class, from, to);

      return max == null ? OptionalLong.empty() : OptionalLong.of(max);
    } catch (DataAccessException exception) {
      throw new TargetAccessException("Unable to read MAX(" + column + ") from table '" + table
        + "' inside a range", exception);
    }
  }

  @Override
  public boolean supportsChunkReconciliation() {
    return true;
  }

  @Override
  public OptionalLong countKeysBetween(
    String table,
    String column,
    Long fromExclusive,
    long toInclusive) {
    String columnName = identifier(column);
    String lowerBound = fromExclusive == null ? "" : quote(columnName) + " > ? AND ";
    String sql = "SELECT COUNT(*) FROM " + qualifiedTable(table)
      + " WHERE " + lowerBound + quote(columnName) + " <= ?";
    Object[] arguments = fromExclusive == null
      ? new Object[]{toInclusive}
      : new Object[]{fromExclusive, toInclusive};

    try {
      Long count = jdbcTemplate.queryForObject(sql, Long.class, arguments);

      return OptionalLong.of(count == null ? 0L : count);
    } catch (DataAccessException exception) {
      throw new TargetAccessException("Unable to count rows of table '" + table
        + "' between keys", exception);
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
      schemaFilter, table);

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
          values.put(column.columnName(), lastValue);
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
    String tableName = schemaFilter == null
      ? quote(table)
      : quote(schemaFilter) + "." + quote(table);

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
      schemaFilter, table);

    for (SequenceColumn column : columns) {
      OptionalLong max = maxKey(table, column.columnName());

      if (max.isEmpty()) {
        continue;
      }

      if (max.getAsLong() == Long.MAX_VALUE) {
        throw new MigrationConfigurationException("MAX(" + column.columnName() + ") of table '"
          + table + "' is Long.MAX_VALUE; the sequence cannot be advanced. "
          + "Set it manually before the application starts.");
      }

      String sequence = serialSequence(table, column.columnName());

      if (sequence == null || sequence.isBlank()) {
        continue;
      }

      SequenceState state = sequenceState(sequence);
      BigInteger next = nextSequenceValue(max.getAsLong(), state, sequence);

      if (next.compareTo(BigInteger.valueOf(state.maxValue())) > 0) {
        throw new MigrationConfigurationException("MAX(" + column.columnName() + ") of table '"
          + table + "' requires sequence value " + next + ", which exceeds the maximum of '"
          + sequence + "' (" + state.maxValue() + "). Set it manually before the application starts.");
      }

      if (next.compareTo(BigInteger.valueOf(Long.MAX_VALUE)) > 0) {
        throw new MigrationConfigurationException("MAX(" + column.columnName() + ") of table '"
          + table + "' is Long.MAX_VALUE; the sequence '" + sequence
          + "' cannot be advanced. Set it manually before the application starts.");
      }

      long nextValue = next.longValueExact();
      long currentValue = state.lastValue() == null ? state.startValue() : state.lastValue();

      if (currentValue >= nextValue) {
        continue;
      }

      if (nextValue < state.minValue()) {
        jdbcTemplate.execute("ALTER SEQUENCE " + sequence + " MINVALUE " + nextValue);
      }

      jdbcTemplate.execute("ALTER SEQUENCE " + sequence + " RESTART WITH " + nextValue);
    }
  }

  private SequenceState sequenceState(String sequence) {
    try {
      Long lastValue = jdbcTemplate.queryForObject(
        "SELECT last_value FROM " + sequence, Long.class);

      return jdbcTemplate.queryForObject(
        "SELECT s.start_value, s.min_value, s.max_value, s.increment_by"
          + " FROM pg_sequences s"
          + " WHERE to_regclass(?) = to_regclass(format('%I.%I', s.schemaname, s.sequencename))",
        (resultSet, rowNumber) -> new SequenceState(
          lastValue,
          resultSet.getLong("start_value"),
          resultSet.getLong("min_value"),
          resultSet.getLong("max_value"),
          resultSet.getLong("increment_by")),
        sequence);
    } catch (DataAccessException exception) {
      throw new TargetAccessException("Unable to read the sequence state of '" + sequence + "'",
        exception);
    }
  }

  private BigInteger nextSequenceValue(long maximum, SequenceState state, String sequence) {
    if (state.increment() <= 0) {
      throw new MigrationConfigurationException("Sequence '" + sequence
        + "' has a non-positive increment (" + state.increment()
        + "); automatic sequence restart is not supported");
    }

    BigInteger increment = BigInteger.valueOf(state.increment());
    BigInteger steps = BigInteger.valueOf(maximum)
      .subtract(BigInteger.valueOf(state.startValue()))
      .add(BigInteger.ONE)
      .max(BigInteger.ZERO)
      .add(increment)
      .subtract(BigInteger.ONE)
      .divide(increment);

    return BigInteger.valueOf(state.startValue()).add(steps.multiply(increment));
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

    warnAboutSharedTargetPool();

    try {
      connection = dataSource.getConnection();
      connection.setAutoCommit(true);

      if (!tryAcquire(connection, key)) {
        closeQuietly(connection);

        return null;
      }

      return new PostgresAdvisoryLock(key, connection);
    } catch (SQLException exception) {
      closeQuietly(connection);
      throw new TargetAccessException("Unable to acquire a PostgreSQL advisory lock", exception);
    }
  }

  private void warnAboutSharedTargetPool() {
    String targetUrl = properties.getTarget().getUrl();

    if (sharedTargetPoolWarningLogged || (targetUrl != null && !targetUrl.isBlank())) {
      return;
    }

    sharedTargetPoolWarningLogged = true;
    log.warn("The advisory lock holds one target connection for the whole migration. "
      + "A shared pool with a single connection cannot complete a migration; provide at least "
      + "range-parallelism + 1 connections plus a spare for audit and validation, or set "
      + "barge.migration.target.url to let the starter validate and size its own pool.");
  }

  private boolean tryAcquire(Connection connection, long key) throws SQLException {
    try (PreparedStatement statement = connection.prepareStatement("SELECT pg_try_advisory_lock(?)")) {
      statement.setLong(1, key);

      try (ResultSet resultSet = statement.executeQuery()) {
        return resultSet.next() && resultSet.getBoolean(1);
      }
    }
  }

  private void unlock(Connection connection, long key) {
    if (connection == null) {
      return;
    }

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

  /**
   * Session-level advisory lock with a liveness check. If the dedicated connection dies, the lock
   * disappears; {@link #verify()} notices that, reconnects and tries to acquire the same key again.
   * When another instance already took the lock, the migration is aborted instead of continuing
   * without cross-instance protection.
   */
  private final class PostgresAdvisoryLock implements AdvisoryLock {

    private final long key;
    private Connection connection;
    private long lastVerifiedNanos;
    private boolean closed;

    private PostgresAdvisoryLock(long key, Connection connection) {
      this.key = key;
      this.connection = connection;
      this.lastVerifiedNanos = System.nanoTime() - LOCK_VERIFY_INTERVAL_NANOS;
    }

    @Override
    public synchronized void verify() {
      if (closed) {
        throw new MigrationConflictException("The PostgreSQL advisory lock is already released");
      }

      long now = System.nanoTime();

      if (now - lastVerifiedNanos < LOCK_VERIFY_INTERVAL_NANOS) {
        return;
      }

      lastVerifiedNanos = now;

      try {
        if (connection != null && connection.isValid(1)) {
          if (isLockHeld(connection, key)) {
            return;
          }

          log.warn("Advisory-lock connection is alive but lock key {} is no longer held; "
            + "reconnecting", key);
        }
      } catch (SQLException exception) {
        log.debug("Advisory-lock connection is no longer valid; reconnecting", exception);
      }

      reconnect();
    }

    @Override
    public synchronized void close() {
      if (closed) {
        return;
      }

      closed = true;
      unlock(connection, key);
      connection = null;
    }

    private boolean isLockHeld(Connection connection, long lockKey) throws SQLException {
      long high = lockKey >>> 32;
      long low = lockKey & 0xFFFFFFFFL;
      String sql = "SELECT EXISTS (SELECT 1 FROM pg_locks"
        + " WHERE locktype = 'advisory' AND pid = pg_backend_pid() AND granted"
        + " AND objsubid = 1 AND classid::bigint = ? AND objid::bigint = ?)";

      try (PreparedStatement statement = connection.prepareStatement(sql)) {
        statement.setLong(1, high);
        statement.setLong(2, low);

        try (ResultSet resultSet = statement.executeQuery()) {
          return resultSet.next() && resultSet.getBoolean(1);
        }
      }
    }

    private void reconnect() {
      // Try to release the lock explicitly before returning the connection to the pool; a pooled
      // physical session can outlive the lease and would otherwise keep the advisory lock.
      unlock(connection, key);
      connection = null;
      Connection candidate = null;

      try {
        candidate = dataSource.getConnection();
        candidate.setAutoCommit(true);

        if (!tryAcquire(candidate, key)) {
          closeQuietly(candidate);
          throw new MigrationConflictException("The PostgreSQL advisory lock was lost and is now "
            + "held by another instance; the migration is aborted");
        }

        connection = candidate;
      } catch (SQLException exception) {
        closeQuietly(candidate);
        throw new TargetAccessException(
          "Unable to re-acquire the PostgreSQL advisory lock", exception);
      }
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
    Map<String, String> rowKeys = RowKeyResolver.resolve(plan, rows);

    try {
      int[] counts = jdbcTemplate.batchUpdate(sql, new BatchPreparedStatementSetter() {

        @Override
        public void setValues(PreparedStatement statement, int rowIndex) throws SQLException {
          Map<String, Object> row = rows.get(rowIndex);

          for (int index = 0; index < plan.columns().size(); index++) {
            ColumnPlan column = plan.columns().get(index);
            statement.setObject(index + 1,
              formatter.toJdbcValue(RowKeyResolver.value(row, rowKeys.get(column.sourceColumn())),
                column.targetTypeName()));
          }
        }

        @Override
        public int getBatchSize() {
          return rows.size();
        }
      });

      return insertedRows(counts);
    } catch (DataIntegrityViolationException exception) {
      throw new MigrationConflictException("Insert into '" + plan.targetTable()
        + "' violates a constraint", exception);
    } catch (DataAccessException exception) {
      throw new TargetAccessException("Unable to insert into PostgreSQL table '"
        + plan.targetTable() + "'", exception);
    }
  }

  /**
   * Sums JDBC batch counts instead of assuming {@code rows.size()}. A plain INSERT either inserts
   * one row or throws; when the driver reports {@link Statement#SUCCESS_NO_INFO} it cannot provide
   * an exact count, so one successful batch entry is counted as one inserted row.
   */
  private long insertedRows(int[] counts) {
    long inserted = 0;

    for (int count : counts) {
      if (count == Statement.SUCCESS_NO_INFO) {
        inserted++;
      } else if (count > 0) {
        inserted += count;
      }
    }

    return inserted;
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
    Class<?> pgConnectionType = PgCopy.CONNECTION_TYPE;

    if (pgConnectionType == null || PgCopy.COPY_API == null) {
      return null;
    }

    Object pgConnection;

    try {
      pgConnection = connection.unwrap(pgConnectionType);
    } catch (SQLException exception) {
      return null;
    }

    try {
      Object copyApi = PgCopy.COPY_API.invoke(pgConnection);
      Method copyIn = ReflectionMethods.find(copyApi.getClass(), "copyIn", String.class, Reader.class);

      if (copyIn == null) {
        throw new SQLException("PostgreSQL COPY API is not available");
      }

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

  private String resolveTable(Connection connection, String table) throws SQLException {
    String cacheKey = table.toLowerCase(Locale.ROOT);
    String cached = resolvedTables.get(cacheKey);

    if (cached != null) {
      return cached;
    }

    String candidate = identifier(table);
    String resolved = loadTableNames(connection).stream()
      .filter(name -> name.equalsIgnoreCase(candidate))
      .findFirst()
      .orElseThrow(() -> new TargetAccessException(
        "PostgreSQL target table '" + table + "' does not exist"));

    resolvedTables.putIfAbsent(cacheKey, resolved);

    return resolved;
  }

  private List<String> loadTableNames(Connection connection) throws SQLException {
    List<String> tables = JdbcTableMetadataReader.readTableNames(
      connection, currentSchema(connection), "%", "TABLE", "PARTITIONED TABLE");
    Set<String> partitions = loadPartitionNames(connection);

    if (!partitions.isEmpty()) {
      tables.removeIf(partitions::contains);
    }

    for (String table : tables) {
      resolvedTables.putIfAbsent(table.toLowerCase(Locale.ROOT), table);
    }

    return tables;
  }

  /**
   * Lists child partitions of the current target schema. They are excluded from {@link #listTables()}
   * so a migration writes through the partitioned parent instead of addressing a partition directly.
   */
  private Set<String> loadPartitionNames(Connection connection) throws SQLException {
    String schema = currentSchema(connection);
    String sql = "SELECT c.relname FROM pg_catalog.pg_class c"
      + " JOIN pg_catalog.pg_namespace n ON n.oid = c.relnamespace"
      + " WHERE c.relkind IN ('r', 'p') AND c.relispartition"
      + (schema == null ? " AND n.nspname = current_schema()" : " AND n.nspname = ?");
    Set<String> partitions = new HashSet<>();

    try (PreparedStatement statement = connection.prepareStatement(sql)) {
      if (schema != null) {
        statement.setString(1, schema);
      }

      try (ResultSet resultSet = statement.executeQuery()) {
        while (resultSet.next()) {
          partitions.add(resultSet.getString(1));
        }
      }
    }

    return partitions;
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

  /**
   * Accepts only unquoted ASCII identifiers. Quoted names (non-ASCII, leading digits, embedded
   * spaces) are rejected deliberately: identifiers are interpolated into SQL after quoting, and
   * this whitelist keeps the generated statements safe. Map such objects to a valid unquoted name
   * instead.
   */
  private String identifier(String value) {
    if (value == null || !IDENTIFIER.matcher(value).matches()) {
      throw new MigrationException("Invalid table or column identifier: " + value
        + ". Only unquoted identifiers matching [A-Za-z_][A-Za-z0-9_$]* are supported.");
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

  /**
   * Lazily resolved PostgreSQL COPY bridge. The PostgreSQL driver is optional, so the type and
   * method are looked up reflectively once instead of on every chunk.
   */
  private static final class PgCopy {

    private static final Class<?> CONNECTION_TYPE = loadConnectionType();
    private static final Method COPY_API = CONNECTION_TYPE == null
      ? null
      : ReflectionMethods.find(CONNECTION_TYPE, "getCopyAPI");

    private PgCopy() {
    }

    private static Class<?> loadConnectionType() {
      try {
        return Class.forName(PG_CONNECTION_CLASS);
      } catch (ClassNotFoundException exception) {
        return null;
      }
    }
  }

  private record SequenceColumn(String columnName, boolean identity) {
  }

  private record SequenceState(
    Long lastValue,
    long startValue,
    long minValue,
    long maxValue,
    long increment) {
  }
}
