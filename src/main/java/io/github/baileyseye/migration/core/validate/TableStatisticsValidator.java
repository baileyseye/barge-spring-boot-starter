package io.github.baileyseye.migration.core.validate;

import io.github.baileyseye.migration.core.model.ColumnStatistics;
import io.github.baileyseye.migration.core.model.TablePlan;
import io.github.baileyseye.migration.core.model.TableStatistics;
import io.github.baileyseye.migration.core.model.ValidationResult;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;

/**
 * Compares aggregate statistics between Oracle and PostgreSQL.
 *
 * <p>This goes beyond a row count: it also checks non-null counts, distinct counts, exact numeric
 * sums, MIN/MAX values for numerics and dates, total text/binary length and boolean true-counts.
 */
public class TableStatisticsValidator implements MigrationValidator {

  private final TableStatisticsReader reader;

  public TableStatisticsValidator(TableStatisticsReader reader) {
    this.reader = reader;
  }

  @Override
  public List<ValidationResult> validate(List<TablePlan> plans) {
    List<ValidationResult> results = new ArrayList<>(plans.size());

    for (TablePlan plan : plans) {
      TableStatisticsReader.Result statistics = reader.read(plan);
      results.add(new ValidationResult(
        statistics.table(),
        statistics.source().rows(),
        statistics.target().rows(),
        compare(statistics.source(), statistics.target())));
    }

    return results;
  }

  private List<String> compare(TableStatistics source, TableStatistics target) {
    List<String> differences = new ArrayList<>();

    if (source.rows() != target.rows()) {
      differences.add("rows source=" + source.rows() + " target=" + target.rows());
    }

    Set<String> columns = new LinkedHashSet<>(source.columns().keySet());
    columns.addAll(target.columns().keySet());

    for (String column : columns) {
      ColumnStatistics sourceColumn = source.columns().get(column);
      ColumnStatistics targetColumn = target.columns().get(column);

      if (sourceColumn == null || targetColumn == null) {
        differences.add("column '" + column + "' is missing on "
          + (sourceColumn == null ? "source" : "target"));
        continue;
      }

      if (sourceColumn.nonNull() != targetColumn.nonNull()) {
        differences.add("column '" + column + "' nonNull source=" + sourceColumn.nonNull()
          + " target=" + targetColumn.nonNull());
      }

      if (!Objects.equals(sourceColumn.distinctCount(), targetColumn.distinctCount())) {
        differences.add("column '" + column + "' distinct source=" + sourceColumn.distinctCount()
          + " target=" + targetColumn.distinctCount());
      }

      if (!equalSum(sourceColumn.numericSum(), targetColumn.numericSum())) {
        differences.add("column '" + column + "' sum source=" + sourceColumn.numericSum()
          + " target=" + targetColumn.numericSum());
      }

      if (!Objects.equals(sourceColumn.min(), targetColumn.min())) {
        differences.add("column '" + column + "' min source=" + sourceColumn.min()
          + " target=" + targetColumn.min());
      }

      if (!Objects.equals(sourceColumn.max(), targetColumn.max())) {
        differences.add("column '" + column + "' max source=" + sourceColumn.max()
          + " target=" + targetColumn.max());
      }

      if (!Objects.equals(sourceColumn.totalLength(), targetColumn.totalLength())) {
        differences.add("column '" + column + "' length source=" + sourceColumn.totalLength()
          + " target=" + targetColumn.totalLength());
      }

      if (!Objects.equals(sourceColumn.trueCount(), targetColumn.trueCount())) {
        differences.add("column '" + column + "' trueCount source=" + sourceColumn.trueCount()
          + " target=" + targetColumn.trueCount());
      }
    }

    return differences;
  }

  private boolean equalSum(BigDecimal source, BigDecimal target) {
    if (source == null || target == null) {
      return source == null && target == null;
    }

    return source.compareTo(target) == 0;
  }
}
