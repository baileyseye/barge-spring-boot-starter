package io.github.baileyseye.migration.core.reader;

import java.util.List;
import java.util.function.Consumer;

/** Source row reading SPI. */
public interface RowReader {

  /**
   * Streams rows of a table in chunks.
   *
   * @param table      source table name
   * @param columns    columns to select, in target order
   * @param keyColumn  numeric primary key for keyset pagination, or {@code null} for a plain scan
   * @param afterKey   exclusive lower bound for the first keyset chunk
   * @param chunkSize  maximum rows per chunk
   * @param consumer   receives chunks in database order
   */
  void forEachChunk(
    String table,
    List<String> columns,
    String keyColumn,
    Long afterKey,
    int chunkSize,
    Consumer<RowChunk> consumer
  );
}
