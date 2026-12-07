package io.github.baileyseye.migration.core.writer;

import io.github.baileyseye.migration.core.model.ColumnPlan;
import io.github.baileyseye.migration.core.model.TablePlan;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Resolves planned source column names to the keys actually present in a chunk's rows.
 *
 * <p>The built-in Oracle reader uses the planned names verbatim, so the resolved key is normally
 * the same string. Resolving once per chunk keeps a case-insensitive fallback out of the per-row,
 * per-column hot path while still supporting custom readers that return different casing.
 */
final class RowKeyResolver {

  private RowKeyResolver() {
  }

  static Map<String, String> resolve(TablePlan plan, List<Map<String, Object>> rows) {
    Map<String, String> resolved = new LinkedHashMap<>();

    if (rows.isEmpty()) {
      for (ColumnPlan column : plan.columns()) {
        resolved.put(column.sourceColumn(), column.sourceColumn());
      }

      return resolved;
    }

    Map<String, String> keysByLowerName = new LinkedHashMap<>();

    for (String key : rows.get(0).keySet()) {
      keysByLowerName.put(key.toLowerCase(Locale.ROOT), key);
    }

    for (ColumnPlan column : plan.columns()) {
      String sourceColumn = column.sourceColumn();
      resolved.put(sourceColumn,
        keysByLowerName.getOrDefault(sourceColumn.toLowerCase(Locale.ROOT), sourceColumn));
    }

    return resolved;
  }

  /**
   * Returns the value for the resolved key. A row with unexpected casing still falls back to a
   * case-insensitive lookup, but the normal path is a direct map hit.
   */
  static Object value(Map<String, Object> row, String key) {
    Object direct = row.get(key);

    if (direct != null || row.containsKey(key)) {
      return direct;
    }

    return row.entrySet().stream()
      .filter(entry -> entry.getKey().equalsIgnoreCase(key))
      .map(Map.Entry::getValue)
      .findFirst()
      .orElse(null);
  }
}
