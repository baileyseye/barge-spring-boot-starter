package io.eyesyes.migration.core.validate;

import io.eyesyes.migration.core.model.TablePlan;
import io.eyesyes.migration.core.model.ValidationResult;
import java.util.List;

/** Post-load validation SPI. */
public interface MigrationValidator {

  List<ValidationResult> validate(List<TablePlan> plans);
}
