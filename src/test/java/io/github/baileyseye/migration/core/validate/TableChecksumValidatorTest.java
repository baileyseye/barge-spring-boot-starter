package io.github.baileyseye.migration.core.validate;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import io.github.baileyseye.migration.core.model.ColumnPlan;
import io.github.baileyseye.migration.core.model.TablePlan;
import io.github.baileyseye.migration.core.model.ValidationResult;
import java.math.BigInteger;
import java.util.List;
import org.junit.jupiter.api.Test;

class TableChecksumValidatorTest {

  private final TableChecksumReader reader = mock(TableChecksumReader.class);
  private final TableChecksumValidator validator = new TableChecksumValidator(reader);
  private final TablePlan plan = new TablePlan("users", "users", List.of(
    new ColumnPlan("ID", "id", "bigint")), "ID", "id");

  @Test
  void passesWhenFullChecksumsMatch() {
    when(reader.read(plan)).thenReturn(new TableChecksumReader.Result(
      "users", new BigInteger("123"), new BigInteger("123")));

    List<ValidationResult> results = validator.validate(List.of(plan));

    assertThat(results).singleElement().satisfies(result -> {
      assertThat(result.matches()).isTrue();
      assertThat(result.differences()).isEmpty();
    });
  }

  @Test
  void reportsChecksumDifference() {
    when(reader.read(plan)).thenReturn(new TableChecksumReader.Result(
      "users", new BigInteger("123"), new BigInteger("456")));

    List<ValidationResult> results = validator.validate(List.of(plan));

    assertThat(results).singleElement().satisfies(result -> {
      assertThat(result.matches()).isFalse();
      assertThat(result.differences())
        .anyMatch(difference -> difference.startsWith("full checksum"));
    });
  }
}
