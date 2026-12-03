package io.github.baileyseye.migration.core.validate;

import io.github.baileyseye.migration.core.model.TablePlan;
import io.github.baileyseye.migration.core.model.ValidationResult;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Runs several validators and merges their per-table findings. */
public class CompositeMigrationValidator implements MigrationValidator {

  private final List<MigrationValidator> delegates;

  public CompositeMigrationValidator(List<MigrationValidator> delegates) {
    this.delegates = List.copyOf(delegates);
  }

  @Override
  public List<ValidationResult> validate(List<TablePlan> plans) {
    Map<String, ValidationResult> merged = new LinkedHashMap<>();

    for (MigrationValidator delegate : delegates) {
      for (ValidationResult result : delegate.validate(plans)) {
        ValidationResult existing = merged.get(result.table());

        if (existing == null) {
          merged.put(result.table(), result);
          continue;
        }

        List<String> differences = new ArrayList<>(existing.differences());
        differences.addAll(result.differences());
        merged.put(result.table(), new ValidationResult(
          result.table(),
          existing.sourceRows() >= 0 ? existing.sourceRows() : result.sourceRows(),
          existing.targetRows() >= 0 ? existing.targetRows() : result.targetRows(),
          differences));
      }
    }

    return List.copyOf(merged.values());
  }
}
