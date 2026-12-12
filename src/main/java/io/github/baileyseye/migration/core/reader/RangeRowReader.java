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

  /**
   * Counts source rows in the inclusive key range. The default returns empty, which keeps custom
   * readers backward compatible and lets the loader fall back to span-based range splitting.
   *
   * @since 0.5.0
   */
  default OptionalLong countRows(
    String table,
    String keyColumn,
    long fromInclusive,
    long toInclusive) {
    return OptionalLong.empty();
  }

  /** Reads up to {@code limit} rows inside {@code (afterKey, maxKeyInclusive]} ordered by key. */
  List<Map<String, Object>> readPage(
    String table,
    List<String> columns,
    String keyColumn,
    long afterKey,
    long maxKeyInclusive,
    int limit
  );

  /**
   * Reads up to {@code limit} rows inside {@code (afterKey, maxKeyInclusive]} ordered by key.
   *
   * <p>A {@code null} {@code afterKey} means that the range has no lower bound, which is required
   * for the first range when the source contains {@link Long#MIN_VALUE}. The default implementation
   * keeps third-party readers source-compatible by mapping {@code null} to {@code Long.MIN_VALUE};
   * implement this overload to handle the minimum key correctly.
   *
   * @since 0.4.0
   */
  default List<Map<String, Object>> readPage(
    String table,
    List<String> columns,
    String keyColumn,
    Long afterKey,
    long maxKeyInclusive,
    int limit) {
    return readPage(table, columns, keyColumn,
      afterKey == null ? Long.MIN_VALUE : afterKey, maxKeyInclusive, limit);
  }
}
