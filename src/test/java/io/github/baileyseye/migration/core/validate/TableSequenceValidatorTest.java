package io.github.baileyseye.migration.core.validate;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import io.github.baileyseye.migration.core.model.ColumnPlan;
import io.github.baileyseye.migration.core.model.TablePlan;
import io.github.baileyseye.migration.core.model.ValidationResult;
import io.github.baileyseye.migration.core.writer.TargetWriter;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.OptionalLong;
import org.junit.jupiter.api.Test;

class TableSequenceValidatorTest {

  private final TargetWriter targetWriter = mock(TargetWriter.class);
  private final TableSequenceValidator validator = new TableSequenceValidator(targetWriter);

  private final TablePlan plan = new TablePlan(
    "USERS", "users", List.of(new ColumnPlan("ID", "id", "BIGINT")), "ID", "id");

  @Test
  void passesWhenSequenceIsAtOrAboveTheMaximumKey() {
    when(targetWriter.sequenceLastValues("users")).thenReturn(Map.of("id", 42L));
    when(targetWriter.maxKey("users", "id")).thenReturn(OptionalLong.of(42L));

    List<ValidationResult> results = validator.validate(List.of(plan));

    assertThat(results).singleElement().satisfies(result -> {
      assertThat(result.matches()).isTrue();
      assertThat(result.differences()).isEmpty();
    });
  }

  @Test
  void reportsMismatchWhenSequenceLagsBehindTheMaximumKey() {
    when(targetWriter.sequenceLastValues("users")).thenReturn(Map.of("id", 10L));
    when(targetWriter.maxKey("users", "id")).thenReturn(OptionalLong.of(42L));

    List<ValidationResult> results = validator.validate(List.of(plan));

    assertThat(results).singleElement().satisfies(result -> {
      assertThat(result.matches()).isFalse();
      assertThat(result.sourceRows()).isEqualTo(-1);
      assertThat(result.targetRows()).isEqualTo(-1);
      assertThat(result.differences())
        .containsExactly("sequence last_value=10 < MAX(id)=42");
    });
  }

  @Test
  void skipsTablesWithoutSequenceColumns() {
    when(targetWriter.sequenceLastValues("users")).thenReturn(Map.of());

    assertThat(validator.validate(List.of(plan))).isEmpty();
  }

  @Test
  void skipsEmptyTarget() {
    when(targetWriter.sequenceLastValues("users")).thenReturn(Map.of("id", 5L));
    when(targetWriter.maxKey("users", "id")).thenReturn(OptionalLong.empty());

    assertThat(validator.validate(List.of(plan))).isEmpty();
  }

  @Test
  void checksEverySequenceColumnEvenWithoutAKeyset() {
    TablePlan noKey = new TablePlan("LOG", "log",
      List.of(new ColumnPlan("MSG", "msg", "TEXT")), null, null);
    when(targetWriter.sequenceLastValues("log")).thenReturn(Map.of("id", 5L, "other", 100L));
    when(targetWriter.maxKey("log", "id")).thenReturn(OptionalLong.of(10L));
    when(targetWriter.maxKey("log", "other")).thenReturn(OptionalLong.of(50L));

    List<ValidationResult> results = validator.validate(List.of(noKey));

    assertThat(results).singleElement().satisfies(result -> {
      assertThat(result.matches()).isFalse();
      assertThat(result.differences())
        .containsExactly("sequence last_value=5 < MAX(id)=10");
    });
  }

  @Test
  void skipsNullLastValues() {
    Map<String, Long> values = new HashMap<>();
    values.put("id", null);
    when(targetWriter.sequenceLastValues("users")).thenReturn(values);

    assertThat(validator.validate(List.of(plan))).isEmpty();
  }

  @Test
  void skipsWhenTheWriterDoesNotSupportSequenceValidation() {
    when(targetWriter.sequenceLastValues("users"))
      .thenThrow(new UnsupportedOperationException("unsupported"));

    assertThat(validator.validate(List.of(plan))).isEmpty();
  }
}
