package io.github.baileyseye.migration.core.reader;

import java.util.List;
import java.util.Map;

/** A chunk of source rows and the last seen keyset value (may be null). */
public record RowChunk(List<Map<String, Object>> rows, Long lastKey) {

  public RowChunk {
    rows = List.copyOf(rows);
  }
}
