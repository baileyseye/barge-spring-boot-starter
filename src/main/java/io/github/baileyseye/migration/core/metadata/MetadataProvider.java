package io.github.baileyseye.migration.core.metadata;

import io.github.baileyseye.migration.core.model.ColumnMetadata;
import io.github.baileyseye.migration.core.model.PrimaryKeyMetadata;
import java.math.BigDecimal;
import java.util.List;
import java.util.Optional;

/** Source metadata SPI. Replace the default bean to support a non-standard Oracle catalog. */
public interface MetadataProvider {

  List<String> listTables();

  List<ColumnMetadata> listColumns(String table);

  Optional<PrimaryKeyMetadata> primaryKey(String table);

  long countRows(String table);

  /**
   * Returns the actual minimum and maximum of a numeric key column.
   *
   * <p>The default returns empty so custom providers keep the conservative declared-precision
   * check. The built-in Oracle provider implements it, which lets common {@code NUMBER(19)} keys
   * with values that fit in a 64-bit integer pass planning.
   */
  default Optional<NumericRange> numericRange(String table, String column) {
    return Optional.empty();
  }

  /** Inclusive numeric range; bounds are null when the table is empty. */
  record NumericRange(BigDecimal minimum, BigDecimal maximum) {
  }
}
