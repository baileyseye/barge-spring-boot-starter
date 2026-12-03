package io.eyesyes.migration.core.writer;

import io.eyesyes.migration.core.model.ColumnMetadata;
import io.eyesyes.migration.core.model.PrimaryKeyMetadata;
import io.eyesyes.migration.core.model.TablePlan;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/** Target writer SPI. Replace the default bean to use a different PostgreSQL access strategy. */
public interface TargetWriter {

  List<String> listTables();

  List<ColumnMetadata> listColumns(String table);

  Optional<PrimaryKeyMetadata> primaryKey(String table);

  List<String> referencedTables(String table);

  long countRows(String table);

  boolean isEmpty(String table);

  long maxKey(String table, String column);

  void truncate(List<String> tables);

  long write(TablePlan plan, List<Map<String, Object>> rows, String mode);

  void restartSequences(String table);

  void analyze(String table);

  AdvisoryLock tryLock(long key);

  /** Session-level PostgreSQL advisory lock. */
  interface AdvisoryLock extends AutoCloseable {

    @Override
    void close();
  }
}
