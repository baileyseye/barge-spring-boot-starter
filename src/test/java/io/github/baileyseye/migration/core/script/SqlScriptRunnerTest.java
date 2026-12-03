package io.github.baileyseye.migration.core.script;

import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.atLeastOnce;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import io.github.baileyseye.migration.core.exception.MigrationException;
import java.sql.Connection;
import java.sql.Statement;
import java.util.function.Consumer;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.core.io.DefaultResourceLoader;
import org.springframework.core.io.ResourceLoader;
import org.springframework.jdbc.core.ConnectionCallback;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.support.TransactionTemplate;

class SqlScriptRunnerTest {

  private final JdbcTemplate jdbcTemplate = mock(JdbcTemplate.class);
  private final TransactionTemplate transactionTemplate = mock(TransactionTemplate.class);
  private final ResourceLoader resourceLoader = new DefaultResourceLoader();
  private final SqlScriptRunner runner = new SqlScriptRunner(
    jdbcTemplate, transactionTemplate, resourceLoader);

  @BeforeEach
  void setUp() {
    doAnswer(invocation -> {
      @SuppressWarnings("unchecked")
      Consumer<Object> action = invocation.getArgument(0);
      action.accept(null);

      return null;
    }).when(transactionTemplate).executeWithoutResult(any());
  }

  @Test
  void skipsBlankLocations() {
    runner.runPreLoad("  ");
    runner.runPostLoad(null);
    runner.runFailure("");

    verifyNoInteractions(jdbcTemplate, transactionTemplate);
  }

  @Test
  void failsWhenTheResourceDoesNotExist() {
    assertThatThrownBy(() -> runner.runPreLoad("classpath:sql/missing-script.sql"))
      .isInstanceOf(MigrationException.class)
      .hasMessageContaining("was not found");
  }

  @Test
  void executesAClasspathScriptInsideTheTransaction() throws Exception {
    Connection connection = mock(Connection.class);
    Statement statement = mock(Statement.class);
    when(connection.createStatement()).thenReturn(statement);
    when(statement.execute(anyString())).thenReturn(false);
    when(statement.getUpdateCount()).thenReturn(-1);
    when(statement.getMoreResults()).thenReturn(false);
    when(jdbcTemplate.execute(any(ConnectionCallback.class))).thenAnswer(invocation -> {
      ConnectionCallback<?> callback = invocation.getArgument(0);

      return callback.doInConnection(connection);
    });

    runner.runPostLoad("classpath:sql/pre-load.sql");

    verify(transactionTemplate).executeWithoutResult(any());
    verify(statement, atLeastOnce()).execute(anyString());
  }
}
