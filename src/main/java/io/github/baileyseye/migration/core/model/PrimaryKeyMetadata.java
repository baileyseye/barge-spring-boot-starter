package io.github.baileyseye.migration.core.model;

import java.util.List;

/** Primary key metadata. Composite keys keep their key sequence order. */
public record PrimaryKeyMetadata(String name, List<String> columns) {

  public PrimaryKeyMetadata {
    columns = List.copyOf(columns);
  }

  public boolean singleColumn() {
    return columns.size() == 1;
  }
}
