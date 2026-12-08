package io.github.baileyseye.migration.core.metadata;

import io.github.baileyseye.migration.config.BargeMigrationProperties;
import io.github.baileyseye.migration.core.exception.SourceAccessException;
import io.github.baileyseye.migration.core.model.ColumnMetadata;
import io.github.baileyseye.migration.core.model.PrimaryKeyMetadata;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import javax.sql.DataSource;
import org.springframework.jdbc.core.JdbcTemplate;

/**
 * Default Oracle metadata provider.
 *
 * <p>Oracle stores unquoted identifiers in upper case; the provider therefore uses the configured
 * schema verbatim and lets the JDBC driver apply its normal identifier rules.
 */
public class OracleMetadataProvider implements MetadataProvider {

  private final DataSource dataSource;
  private final JdbcTemplate jdbcTemplate;
  private final BargeMigrationProperties properties;

  public OracleMetadataProvider(
    DataSource dataSource,
    JdbcTemplate jdbcTemplate,
    BargeMigrationProperties properties) {
    this.dataSource = dataSource;
    this.jdbcTemplate = jdbcTemplate;
    this.properties = properties;
  }

  @Override
  public List<String> listTables() {
    try (Connection connection = dataSource.getConnection()) {
      return JdbcTableMetadataReader.readTableNames(connection, schema(connection), "%");
    } catch (SQLException exception) {
      throw new SourceAccessException("Unable to list Oracle tables", exception);
    }
  }

  @Override
  public List<ColumnMetadata> listColumns(String table) {
    try (Connection connection = dataSource.getConnection()) {
      return JdbcTableMetadataReader.readColumns(connection, schema(connection), table);
    } catch (SQLException exception) {
      throw new SourceAccessException("Unable to read Oracle columns of table '" + table + "'", exception);
    }
  }

  @Override
  public Optional<PrimaryKeyMetadata> primaryKey(String table) {
    try (Connection connection = dataSource.getConnection()) {
      return JdbcTableMetadataReader.readPrimaryKey(connection, schema(connection), table);
    } catch (SQLException exception) {
      throw new SourceAccessException("Unable to read the Oracle primary key of table '" + table + "'", exception);
    }
  }

  @Override
  public Optional<NumericRange> numericRange(String table, String column) {
    String sql = "SELECT MIN(" + quote(column) + "), MAX(" + quote(column) + ") FROM "
      + qualifiedTable(table);

    try {
      NumericRange range = jdbcTemplate.query(sql, resultSet -> {
        if (!resultSet.next()) {
          return new NumericRange(null, null);
        }

        return new NumericRange(resultSet.getBigDecimal(1), resultSet.getBigDecimal(2));
      });

      return Optional.ofNullable(range);
    } catch (RuntimeException exception) {
      throw new SourceAccessException("Unable to read the numeric key range of Oracle table '"
        + table + "." + column + "'", exception);
    }
  }

  @Override
  public long countRows(String table) {
    String sql = "SELECT COUNT(*) FROM " + qualifiedTable(table);

    try {
      Long count = jdbcTemplate.queryForObject(sql, Long.class);

      return count == null ? 0 : count;
    } catch (RuntimeException exception) {
      throw new SourceAccessException("Unable to count Oracle rows of table '" + table + "'", exception);
    }
  }

  private String schema(Connection connection) throws SQLException {
    String configured = properties.getSource().getSchema();

    if (configured != null && !configured.isBlank()) {
      return configured.trim().toUpperCase(Locale.ROOT);
    }

    String username = properties.getSource().getUsername();

    if (username != null && !username.isBlank()) {
      return username.trim().toUpperCase(Locale.ROOT);
    }

    return connection.getSchema();
  }

  private String qualifiedTable(String table) {
    String configured = properties.getSource().getSchema();
    String schema = configured == null || configured.isBlank()
      ? properties.getSource().getUsername()
      : configured;

    if (schema == null || schema.isBlank()) {
      return quote(table);
    }

    return quote(schema.trim().toUpperCase(Locale.ROOT)) + "." + quote(table);
  }

  private String quote(String identifier) {
    return "\"" + identifier.replace("\"", "\"\"") + "\"";
  }
}
