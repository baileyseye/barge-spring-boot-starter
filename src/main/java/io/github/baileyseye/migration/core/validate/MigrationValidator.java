package io.github.baileyseye.migration.core.validate;

import io.github.baileyseye.migration.core.model.TablePlan;
import io.github.baileyseye.migration.core.model.ValidationResult;
import java.util.List;

/** Post-load validation SPI. */
public interface MigrationValidator {

  List<ValidationResult> validate(List<TablePlan> plans);
}
