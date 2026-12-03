package io.github.baileyseye.migration.core.metadata;

import io.github.baileyseye.migration.core.model.ColumnMetadata;
import io.github.baileyseye.migration.core.model.PrimaryKeyMetadata;
import java.util.List;
import java.util.Optional;

/** Source metadata SPI. Replace the default bean to support a non-standard Oracle catalog. */
public interface MetadataProvider {

  List<String> listTables();

  List<ColumnMetadata> listColumns(String table);

  Optional<PrimaryKeyMetadata> primaryKey(String table);

  long countRows(String table);
}
