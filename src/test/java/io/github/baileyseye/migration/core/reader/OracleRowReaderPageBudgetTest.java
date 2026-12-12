package io.github.baileyseye.migration.core.reader;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.github.baileyseye.migration.core.exception.MigrationConfigurationException;
import org.junit.jupiter.api.Test;

class OracleRowReaderPageBudgetTest {

  @Test
  void rejectsAByteThatDoesNotFitTheRemainingPage() {
    OracleRowReader.PageBudget budget = new OracleRowReader.PageBudget(10, "app_users");
    budget.reserve(6);

    assertThatThrownBy(() -> budget.reserve(5))
      .isInstanceOf(MigrationConfigurationException.class)
      .hasMessageContaining("max-lob-page-bytes=10");
  }

  @Test
  void disablesTheLimitWhenTheBudgetIsZero() {
    OracleRowReader.PageBudget budget = new OracleRowReader.PageBudget(0, "app_users");

    assertThatCode(() -> budget.reserve(Long.MAX_VALUE)).doesNotThrowAnyException();
  }
}
