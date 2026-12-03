package io.github.baileyseye.migration.core.validate;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import io.github.baileyseye.migration.core.model.ColumnPlan;
import io.github.baileyseye.migration.core.model.ColumnStatistics;
import io.github.baileyseye.migration.core.model.TablePlan;
import io.github.baileyseye.migration.core.model.TableStatistics;
import io.github.baileyseye.migration.core.model.ValidationResult;
import java.math.BigDecimal;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class TableStatisticsValidatorTest {

  private final TableStatisticsReader reader = mock(TableStatisticsReader.class);
  private final TableStatisticsValidator validator = new TableStatisticsValidator(reader);

  @Test
  void passesWhenAllAggregatesMatch() {
    TablePlan plan = plan();
    TableStatistics statistics = new TableStatistics(2, Map.of(
      "id", new ColumnStatistics(2, 2L, new BigDecimal("3"), "1", "2", null, null)));
    when(reader.read(plan)).thenReturn(new TableStatisticsReader.Result("users", statistics, statistics));

    List<ValidationResult> results = validator.validate(List.of(plan));

    assertThat(results).singleElement().satisfies(result -> {
      assertThat(result.matches()).isTrue();
      assertThat(result.differences()).isEmpty();
    });
  }

  @Test
  void reportsAggregateAndRowCountDifferences() {
    TablePlan plan = plan();
    TableStatistics source = new TableStatistics(2, Map.of(
      "id", new ColumnStatistics(2, 2L, new BigDecimal("3"), "1", "2", null, null)));
    TableStatistics target = new TableStatistics(3, Map.of(
      "id", new ColumnStatistics(3, 2L, new BigDecimal("4"), "1", "3", null, null)));
    when(reader.read(plan)).thenReturn(new TableStatisticsReader.Result("users", source, target));

    List<ValidationResult> results = validator.validate(List.of(plan));

    assertThat(results).singleElement().satisfies(result -> {
      assertThat(result.matches()).isFalse();
      assertThat(result.differences()).anyMatch(difference -> difference.startsWith("rows "));
      assertThat(result.differences()).anyMatch(difference -> difference.contains("nonNull"));
      assertThat(result.differences()).anyMatch(difference -> difference.contains("sum"));
      assertThat(result.differences()).anyMatch(difference -> difference.contains("max"));
    });
  }

  private TablePlan plan() {
    return new TablePlan("users", "users", List.of(
      new ColumnPlan("ID", "id", "bigint")), "ID", "id");
  }
}

