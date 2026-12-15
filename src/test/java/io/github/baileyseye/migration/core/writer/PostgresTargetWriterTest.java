package io.github.baileyseye.migration.core.writer;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import io.github.baileyseye.migration.config.BargeMigrationProperties;
import io.github.baileyseye.migration.core.exception.MigrationConfigurationException;
import io.github.baileyseye.migration.core.exception.MigrationConflictException;
import io.github.baileyseye.migration.core.model.ColumnPlan;
import io.github.baileyseye.migration.core.model.TablePlan;
import java.sql.Connection;
import java.sql.DatabaseMetaData;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.List;
import java.util.Map;
import javax.sql.DataSource;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.BatchPreparedStatementSetter;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.support.TransactionSynchronizationManager;

class PostgresTargetWriterTest {

  private final DataSource dataSource = mock(DataSource.class);
  private final JdbcTemplate jdbcTemplate = mock(JdbcTemplate.class);
  private final PostgresTargetWriter writer = new PostgresTargetWriter(
    dataSource, jdbcTemplate, new BargeMigrationProperties(), new CopyValueFormatter());

  private final TablePlan plan = new TablePlan("src", "app_users",
    List.of(new ColumnPlan("ID", "id", "bigint")), "ID", "id");

  @AfterEach
  void clearTransactionState() {
    TransactionSynchronizationManager.setActualTransactionActive(false);
  }

  @Test
  void refusesToVacuumInsideATransaction() {
    TransactionSynchronizationManager.setActualTransactionActive(true);

    assertThatThrownBy(() -> writer.vacuum("app_users"))
      .isInstanceOf(MigrationConfigurationException.class)
      .hasMessageContaining("outside a transaction");

    verifyNoInteractions(jdbcTemplate);
  }

  @Test
  void vacuumsOutsideATransaction() {
    writer.vacuum("app_users");

    verify(jdbcTemplate).execute("VACUUM (ANALYZE) \"app_users\"");
  }

  @Test
  void returnsTheBatchCountReportedByTheDriver() {
    doReturn(new int[]{1, 1}).when(jdbcTemplate)
      .batchUpdate(anyString(), any(BatchPreparedStatementSetter.class));

    long written = writer.write(plan, List.of(Map.of("ID", 1L), Map.of("ID", 2L)));

    assertThat(written).isEqualTo(2);
  }

  @Test
  void countsSuccessWithoutCountAsOneInsertedRow() {
    doReturn(new int[]{Statement.SUCCESS_NO_INFO, Statement.SUCCESS_NO_INFO})
      .when(jdbcTemplate).batchUpdate(anyString(), any(BatchPreparedStatementSetter.class));

    long written = writer.write(plan, List.of(Map.of("ID", 1L), Map.of("ID", 2L)));

    assertThat(written).isEqualTo(2);
  }

  @Test
  void listsPartitionedParentsAndExcludesChildPartitions() throws Exception {
    Connection connection = mock(Connection.class);
    DatabaseMetaData metaData = mock(DatabaseMetaData.class);
    ResultSet tables = mock(ResultSet.class);
    PreparedStatement partitionStatement = mock(PreparedStatement.class);
    ResultSet partitions = mock(ResultSet.class);
    when(dataSource.getConnection()).thenReturn(connection);
    when(connection.getSchema()).thenReturn("public");
    when(connection.getMetaData()).thenReturn(metaData);
    when(metaData.getTables(isNull(), eq("public"), eq("%"), any(String[].class)))
      .thenReturn(tables);
    when(tables.next()).thenReturn(true, true, true, false);
    when(tables.getString("TABLE_SCHEM")).thenReturn("public", "public", "public");
    when(tables.getString("TABLE_NAME")).thenReturn("plain", "pt", "pt_2025");
    when(connection.prepareStatement(anyString())).thenReturn(partitionStatement);
    when(partitionStatement.executeQuery()).thenReturn(partitions);
    when(partitions.next()).thenReturn(true, false);
    when(partitions.getString(1)).thenReturn("pt_2025");

    assertThat(writer.listTables()).containsExactly("plain", "pt");
  }

  @Test
  void returnsNullWhenAnotherInstanceHoldsTheAdvisoryLock() throws Exception {
    Connection connection = lockConnection(false);
    when(dataSource.getConnection()).thenReturn(connection);

    assertThat(writer.tryLock(42L)).isNull();
  }

  @Test
  void reacquiresTheAdvisoryLockAfterTheDedicatedConnectionDies() throws Exception {
    Connection first = lockConnection(true);
    Connection second = lockConnection(true);
    when(dataSource.getConnection()).thenReturn(first, second);
    when(first.isValid(1)).thenReturn(false);

    TargetWriter.AdvisoryLock lock = writer.tryLock(42L);
    lock.verify();

    verify(second).prepareStatement("SELECT pg_try_advisory_lock(?)");
    lock.close();
  }

  @Test
  void failsWhenTheLostLockWasTakenByAnotherInstance() throws Exception {
    Connection first = lockConnection(true);
    Connection second = lockConnection(false);
    when(dataSource.getConnection()).thenReturn(first, second);
    when(first.isValid(1)).thenReturn(false);

    TargetWriter.AdvisoryLock lock = writer.tryLock(42L);

    assertThatThrownBy(lock::verify)
      .isInstanceOf(MigrationConflictException.class)
      .hasMessageContaining("held by another instance");

    lock.close();
  }

  @Test
  void detectsALockReleasedOnAStillValidConnection() throws Exception {
    Connection first = lockConnection(true);
    mockLockHeld(first, false);
    Connection second = lockConnection(true);
    when(dataSource.getConnection()).thenReturn(first, second);
    when(first.isValid(1)).thenReturn(true);
    when(second.isValid(1)).thenReturn(true);

    TargetWriter.AdvisoryLock lock = writer.tryLock(42L);
    lock.verify();

    verify(second).prepareStatement("SELECT pg_try_advisory_lock(?)");
    assertThat(lock).isNotNull();
    lock.close();
  }

  private void mockLockHeld(Connection connection, boolean held) throws SQLException {
    PreparedStatement statement = mock(PreparedStatement.class);
    ResultSet resultSet = mock(ResultSet.class);
    when(connection.prepareStatement(org.mockito.ArgumentMatchers.contains("FROM pg_locks")))
      .thenReturn(statement);
    when(statement.executeQuery()).thenReturn(resultSet);
    when(resultSet.next()).thenReturn(true);
    when(resultSet.getBoolean(1)).thenReturn(held);
  }

  private Connection lockConnection(boolean acquired) throws SQLException {
    Connection connection = mock(Connection.class);
    PreparedStatement statement = mock(PreparedStatement.class);
    ResultSet resultSet = mock(ResultSet.class);
    when(connection.prepareStatement(anyString())).thenReturn(statement);
    when(statement.executeQuery()).thenReturn(resultSet);
    when(resultSet.next()).thenReturn(true);
    when(resultSet.getBoolean(1)).thenReturn(acquired);

    return connection;
  }
}
