package io.github.baileyseye.migration.core.validate;

import io.github.baileyseye.migration.core.model.TablePlan;
import io.github.baileyseye.migration.core.model.ValidationResult;
import java.math.BigInteger;
import java.util.ArrayList;
import java.util.List;

/** Compares a full-table multiset checksum between source and target. */
public class TableChecksumValidator implements MigrationValidator {

  private final TableChecksumReader reader;

  public TableChecksumValidator(TableChecksumReader reader) {
    this.reader = reader;
  }

  @Override
  public List<ValidationResult> validate(List<TablePlan> plans) {
    List<ValidationResult> results = new ArrayList<>(plans.size());

    for (TablePlan plan : plans) {
      TableChecksumReader.Result checksum = reader.read(plan);
      List<String> differences = new ArrayList<>();

      if (!checksum.sourceChecksum().equals(checksum.targetChecksum())) {
        differences.add("full checksum source=" + hex(checksum.sourceChecksum())
          + " target=" + hex(checksum.targetChecksum()));
      }

      results.add(new ValidationResult(plan.targetTable(), -1, -1, differences));
    }

    return results;
  }

  private String hex(BigInteger value) {
    return value.toString(16);
  }
}
