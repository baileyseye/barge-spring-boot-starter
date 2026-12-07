package io.github.baileyseye.migration.core.reader;

import java.util.List;
import java.util.Map;
import java.util.OptionalLong;

/**
 * Optional extension of {@link RowReader} for range-based parallel loading.
 *
 * <p>All methods use inclusive upper bounds and exclusive lower bounds, so adjacent ranges never
 * overlap: a page selects {@code key > afterKey AND key <= maxKeyInclusive}.
 */
public interface RangeRowReader extends RowReader {

  /** Returns the minimum key of a table, or empty when the table has no non-null keys. */
  OptionalLong minKey(String table, String keyColumn);

  /** Returns the maximum key of a table, or empty when the table has no non-null keys. */
  OptionalLong maxKey(String table, String keyColumn);

  /** Reads up to {@code limit} rows inside {@code (afterKey, maxKeyInclusive]} ordered by key. */
  List<Map<String, Object>> readPage(
    String table,
    List<String> columns,
    String keyColumn,
    long afterKey,
    long maxKeyInclusive,
    int limit
  );
}
