package io.github.baileyseye.migration.core.writer;

import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;

import io.github.baileyseye.migration.config.BargeMigrationProperties;
import io.github.baileyseye.migration.core.exception.MigrationConfigurationException;
import javax.sql.DataSource;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.support.TransactionSynchronizationManager;

class PostgresTargetWriterTest {

  private final DataSource dataSource = mock(DataSource.class);
  private final JdbcTemplate jdbcTemplate = mock(JdbcTemplate.class);
  private final PostgresTargetWriter writer = new PostgresTargetWriter(
    dataSource, jdbcTemplate, new BargeMigrationProperties(), new CopyValueFormatter());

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
}
