package io.github.baileyseye.migration.core.validate;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.baileyseye.migration.core.model.ColumnPlan;
import io.github.baileyseye.migration.core.model.TablePlan;
import io.github.baileyseye.migration.core.model.ValidationResult;
import java.util.List;
import org.junit.jupiter.api.Test;

class CompositeMigrationValidatorTest {

  private final TablePlan plan = new TablePlan("users", "users", List.of(
    new ColumnPlan("ID", "id", "bigint")), "ID", "id");

  @Test
  void mergesRowCountsFromStatisticsAndChecksumDifferences() {
    MigrationValidator statistics = plans -> List.of(
      new ValidationResult("users", 2, 3, List.of("rows source=2 target=3")));
    MigrationValidator checksum = plans -> List.of(
      new ValidationResult("users", -1, -1, List.of("full checksum source=1 target=2")));

    List<ValidationResult> results = new CompositeMigrationValidator(
      List.of(statistics, checksum)).validate(List.of(plan));

    assertThat(results).singleElement().satisfies(result -> {
      assertThat(result.sourceRows()).isEqualTo(2);
      assertThat(result.targetRows()).isEqualTo(3);
      assertThat(result.differences()).containsExactly(
        "rows source=2 target=3", "full checksum source=1 target=2");
    });
  }
}
