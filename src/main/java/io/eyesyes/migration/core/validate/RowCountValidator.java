package io.eyesyes.migration.core.validate;

import io.eyesyes.migration.core.metadata.MetadataProvider;
import io.eyesyes.migration.core.model.TablePlan;
import io.eyesyes.migration.core.model.ValidationResult;
import io.eyesyes.migration.core.writer.TargetWriter;
import java.util.ArrayList;
import java.util.List;

/** Compares source and target row counts for every planned table. */
public class RowCountValidator implements MigrationValidator {

  private final MetadataProvider metadataProvider;
  private final TargetWriter targetWriter;

  public RowCountValidator(MetadataProvider metadataProvider, TargetWriter targetWriter) {
    this.metadataProvider = metadataProvider;
    this.targetWriter = targetWriter;
  }

  @Override
  public List<ValidationResult> validate(List<TablePlan> plans) {
    List<ValidationResult> results = new ArrayList<>(plans.size());

    for (TablePlan plan : plans) {
      long sourceRows = metadataProvider.countRows(plan.sourceTable());
      long targetRows = targetWriter.countRows(plan.targetTable());
      results.add(new ValidationResult(plan.targetTable(), sourceRows, targetRows));
    }

    return results;
  }
}
