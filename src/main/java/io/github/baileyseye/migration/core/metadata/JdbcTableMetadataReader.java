package io.github.baileyseye.migration.core.metadata;

import io.github.baileyseye.migration.core.model.ColumnMetadata;
import io.github.baileyseye.migration.core.model.PrimaryKeyMetadata;
import java.sql.Connection;
import java.sql.DatabaseMetaData;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.TreeMap;

/** Reads table, column and primary-key metadata through standard JDBC metadata calls. */
public final class JdbcTableMetadataReader {

  private JdbcTableMetadataReader() {
  }

  public static List<ColumnMetadata> readColumns(Connection connection, String schema, String table)
    throws SQLException {
    return readColumns(connection, schema, table, false);
  }

  /**
   * Reads columns through JDBC metadata. When {@code excludeGenerated} is true, columns reported as
   * {@code IS_GENERATEDCOLUMN=YES} are omitted. The target writer reads them with their
   * {@link ColumnMetadata#generated()} flag so planning can validate generated values without
   * writing them into {@code COPY}.
   */
  public static List<ColumnMetadata> readColumns(
    Connection connection,
    String schema,
    String table,
    boolean excludeGenerated) throws SQLException {
    List<ColumnMetadata> columns = new ArrayList<>();
    DatabaseMetaData metaData = connection.getMetaData();

    try (ResultSet resultSet = metaData.getColumns(null, schema, table, "%")) {
      while (resultSet.next()) {
        String tableSchema = resultSet.getString("TABLE_SCHEM");
        String tableName = resultSet.getString("TABLE_NAME");

        if (schema != null && !schema.equalsIgnoreCase(tableSchema)) {
          continue;
        }

        if (tableName == null || !tableName.equalsIgnoreCase(table)) {
          continue;
        }

        boolean generated = isGeneratedColumn(resultSet);

        if (excludeGenerated && generated) {
          continue;
        }

        columns.add(new ColumnMetadata(
          resultSet.getString("COLUMN_NAME"),
          resultSet.getString("TYPE_NAME"),
          resultSet.getInt("DATA_TYPE"),
          resultSet.getInt("COLUMN_SIZE"),
          resultSet.getInt("DECIMAL_DIGITS"),
          resultSet.getInt("NULLABLE") != DatabaseMetaData.columnNoNulls,
          resultSet.getString("COLUMN_DEF"),
          "YES".equalsIgnoreCase(resultSet.getString("IS_AUTOINCREMENT")),
          generated));
      }
    }

    return columns;
  }

  private static boolean isGeneratedColumn(ResultSet resultSet) {
    try {
      return "YES".equalsIgnoreCase(resultSet.getString("IS_GENERATEDCOLUMN"));
    } catch (SQLException ignored) {
      return false;
    }
  }

  public static Optional<PrimaryKeyMetadata> readPrimaryKey(
    Connection connection,
    String schema,
    String table) throws SQLException {
    Map<Integer, String> columns = new TreeMap<>();
    String name = null;
    DatabaseMetaData metaData = connection.getMetaData();

    try (ResultSet resultSet = metaData.getPrimaryKeys(null, schema, table)) {
      while (resultSet.next()) {
        name = resultSet.getString("PK_NAME");
        columns.put(resultSet.getInt("KEY_SEQ"), resultSet.getString("COLUMN_NAME"));
      }
    }

    if (columns.isEmpty()) {
      return Optional.empty();
    }

    return Optional.of(new PrimaryKeyMetadata(name, List.copyOf(columns.values())));
  }

  public static List<String> readTableNames(
    Connection connection,
    String schema,
    String tablePattern) throws SQLException {
    return readTableNames(connection, schema, tablePattern, "TABLE");
  }

  public static List<String> readTableNames(
    Connection connection,
    String schema,
    String tablePattern,
    String... tableTypes) throws SQLException {
    List<String> tables = new ArrayList<>();
    DatabaseMetaData metaData = connection.getMetaData();
    String[] types = tableTypes == null || tableTypes.length == 0 ? null : tableTypes;

    try (ResultSet resultSet = metaData.getTables(null, schema, tablePattern, types)) {
      while (resultSet.next()) {
        String tableSchema = resultSet.getString("TABLE_SCHEM");

        if (schema != null && !schema.equalsIgnoreCase(tableSchema)) {
          continue;
        }

        tables.add(resultSet.getString("TABLE_NAME"));
      }
    }

    tables.sort(String::compareTo);

    return tables;
  }

  /** Group foreign keys by referenced table for deterministic FK ordering. */
  public static List<String> readReferencedTables(
    Connection connection,
    String schema,
    String table) throws SQLException {
    List<String> referenced = new ArrayList<>();
    DatabaseMetaData metaData = connection.getMetaData();

    try (ResultSet resultSet = metaData.getImportedKeys(null, schema, table)) {
      while (resultSet.next()) {
        String parent = resultSet.getString("PKTABLE_NAME");

        if (parent != null) {
          referenced.add(parent);
        }
      }
    }

    return referenced;
  }
}
