package io.github.baileyseye.migration.core.validate;

import io.github.baileyseye.migration.core.model.TablePlan;
import io.github.baileyseye.migration.core.model.ValidationResult;
import io.github.baileyseye.migration.core.writer.TargetWriter;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.OptionalLong;

/**
 * Verifies that identity and sequence columns are positioned at or above the loaded maximum value.
 *
 * <p>Every sequence-backed column reported by the writer is checked against {@code MAX(column)}.
 * Tables without sequence columns, and writers that do not expose sequence values, are skipped.
 */
public class TableSequenceValidator implements MigrationValidator {

  private final TargetWriter targetWriter;

  public TableSequenceValidator(TargetWriter targetWriter) {
    this.targetWriter = targetWriter;
  }

  @Override
  public List<ValidationResult> validate(List<TablePlan> plans) {
    List<ValidationResult> results = new ArrayList<>();

    for (TablePlan plan : plans) {
      Map<String, Long> lastValues;

      try {
        lastValues = targetWriter.sequenceLastValues(plan.targetTable());
      } catch (UnsupportedOperationException exception) {
        continue;
      }

      List<String> differences = new ArrayList<>();
      boolean checked = false;

      for (Map.Entry<String, Long> entry : lastValues.entrySet()) {
        String column = entry.getKey();
        Long lastValue = entry.getValue();

        if (lastValue == null) {
          continue;
        }

        OptionalLong max = targetWriter.maxKey(plan.targetTable(), column);

        if (max.isEmpty()) {
          continue;
        }

        checked = true;

        if (lastValue < max.getAsLong()) {
          differences.add("sequence last_value=" + lastValue + " < MAX(" + column + ")="
            + max.getAsLong());
        }
      }

      if (checked) {
        results.add(new ValidationResult(plan.targetTable(), -1, -1, differences));
      }
    }

    return results;
  }
}
