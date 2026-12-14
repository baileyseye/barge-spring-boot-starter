package io.github.baileyseye.migration.core.metadata;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.AdditionalMatchers.aryEq;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import io.github.baileyseye.migration.core.model.ColumnMetadata;
import java.sql.Connection;
import java.sql.DatabaseMetaData;
import java.sql.ResultSet;
import java.sql.Types;
import java.util.List;
import org.junit.jupiter.api.Test;

class JdbcTableMetadataReaderTest {

  @Test
  void filtersColumnsByExactTableAndSchema() throws Exception {
    Connection connection = mock(Connection.class);
    DatabaseMetaData metaData = mock(DatabaseMetaData.class);
    ResultSet resultSet = mock(ResultSet.class);
    when(connection.getMetaData()).thenReturn(metaData);
    when(metaData.getColumns(isNull(), eq("public"), eq("a_b"), eq("%"))).thenReturn(resultSet);
    when(resultSet.next()).thenReturn(true, true, true, true, false);
    when(resultSet.getString("TABLE_SCHEM")).thenReturn("public", "public", "public", "other");
    when(resultSet.getString("TABLE_NAME")).thenReturn("a_b", "a_b", "axb", "a_b");
    when(resultSet.getString("COLUMN_NAME")).thenReturn("id", "only_ab", "id", "only_axb");
    when(resultSet.getString("TYPE_NAME")).thenReturn("numeric");
    when(resultSet.getInt("DATA_TYPE")).thenReturn(Types.NUMERIC);
    when(resultSet.getInt("COLUMN_SIZE")).thenReturn(10);
    when(resultSet.getInt("DECIMAL_DIGITS")).thenReturn(0);
    when(resultSet.getInt("NULLABLE")).thenReturn(DatabaseMetaData.columnNullable);

    List<ColumnMetadata> columns = JdbcTableMetadataReader.readColumns(connection, "public", "a_b");

    assertThat(columns).extracting(ColumnMetadata::name).containsExactly("id", "only_ab");
  }

  @Test
  void excludesGeneratedTargetColumns() throws Exception {
    Connection connection = mock(Connection.class);
    DatabaseMetaData metaData = mock(DatabaseMetaData.class);
    ResultSet resultSet = mock(ResultSet.class);
    when(connection.getMetaData()).thenReturn(metaData);
    when(metaData.getColumns(isNull(), eq("public"), eq("gen_target"), eq("%")))
      .thenReturn(resultSet);
    when(resultSet.next()).thenReturn(true, true, false);
    when(resultSet.getString("TABLE_SCHEM")).thenReturn("public", "public");
    when(resultSet.getString("TABLE_NAME")).thenReturn("gen_target", "gen_target");
    when(resultSet.getString("COLUMN_NAME")).thenReturn("id", "doubled");
    when(resultSet.getString("TYPE_NAME")).thenReturn("int8");
    when(resultSet.getInt("DATA_TYPE")).thenReturn(Types.BIGINT);
    when(resultSet.getInt("COLUMN_SIZE")).thenReturn(19);
    when(resultSet.getInt("DECIMAL_DIGITS")).thenReturn(0);
    when(resultSet.getInt("NULLABLE")).thenReturn(DatabaseMetaData.columnNullable);
    when(resultSet.getString("IS_GENERATEDCOLUMN")).thenReturn("NO", "YES");

    List<ColumnMetadata> columns =
      JdbcTableMetadataReader.readColumns(connection, "public", "gen_target", true);

    assertThat(columns).extracting(ColumnMetadata::name).containsExactly("id");
  }

  @Test
  void marksGeneratedColumnsWhenTheyAreIncluded() throws Exception {
    Connection connection = mock(Connection.class);
    DatabaseMetaData metaData = mock(DatabaseMetaData.class);
    ResultSet resultSet = mock(ResultSet.class);
    when(connection.getMetaData()).thenReturn(metaData);
    when(metaData.getColumns(isNull(), eq("public"), eq("gen_target"), eq("%")))
      .thenReturn(resultSet);
    when(resultSet.next()).thenReturn(true, true, false);
    when(resultSet.getString("TABLE_SCHEM")).thenReturn("public", "public");
    when(resultSet.getString("TABLE_NAME")).thenReturn("gen_target", "gen_target");
    when(resultSet.getString("COLUMN_NAME")).thenReturn("id", "doubled");
    when(resultSet.getString("TYPE_NAME")).thenReturn("int8");
    when(resultSet.getInt("DATA_TYPE")).thenReturn(Types.BIGINT);
    when(resultSet.getInt("COLUMN_SIZE")).thenReturn(19);
    when(resultSet.getInt("DECIMAL_DIGITS")).thenReturn(0);
    when(resultSet.getInt("NULLABLE")).thenReturn(DatabaseMetaData.columnNullable);
    when(resultSet.getString("IS_GENERATEDCOLUMN")).thenReturn("NO", "YES");

    List<ColumnMetadata> columns =
      JdbcTableMetadataReader.readColumns(connection, "public", "gen_target", false);

    assertThat(columns).extracting(ColumnMetadata::name).containsExactly("id", "doubled");
    assertThat(columns).extracting(ColumnMetadata::generated).containsExactly(false, true);
  }

  @Test
  void filtersTableNamesByExactSchema() throws Exception {
    Connection connection = mock(Connection.class);
    DatabaseMetaData metaData = mock(DatabaseMetaData.class);
    ResultSet resultSet = mock(ResultSet.class);
    when(connection.getMetaData()).thenReturn(metaData);
    when(metaData.getTables(isNull(), eq("public"), eq("%"), aryEq(new String[]{"TABLE"})))
      .thenReturn(resultSet);
    when(resultSet.next()).thenReturn(true, true, true, false);
    when(resultSet.getString("TABLE_SCHEM")).thenReturn("public", "other", "public");
    when(resultSet.getString("TABLE_NAME")).thenReturn("users", "orders");

    List<String> tables = JdbcTableMetadataReader.readTableNames(connection, "public", "%");

    assertThat(tables).containsExactly("orders", "users");
  }
}
