package io.github.baileyseye.migration.core.writer;

import io.github.baileyseye.migration.core.model.ColumnMetadata;
import io.github.baileyseye.migration.core.model.PrimaryKeyMetadata;
import io.github.baileyseye.migration.core.model.TablePlan;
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

  long write(TablePlan plan, List<Map<String, Object>> rows);

  void restartSequences(String table);

  void analyze(String table);

  /**
   * Returns whether this writer supports range-based resume via {@link #maxKeyBetween}. The default
   * is {@code false} so third-party writers remain compatible.
   */
  default boolean supportsRangeResume() {
    return false;
  }

  /**
   * Returns the maximum key inside {@code [from, to]} or {@link Long#MIN_VALUE} when the range is
   * empty. The default throws {@link UnsupportedOperationException}; writers that return
   * {@code true} from {@link #supportsRangeResume()} must override it.
   */
  default long maxKeyBetween(String table, String column, long from, long to) {
    throw new UnsupportedOperationException("TargetWriter does not support range resume");
  }

  /**
   * Runs {@code VACUUM (ANALYZE)} for one table outside a transaction. The default throws
   * {@link UnsupportedOperationException}; PostgreSQL implementations override it.
   */
  default void vacuum(String table) {
    throw new UnsupportedOperationException("TargetWriter does not support VACUUM");
  }

  /**
   * Returns the current {@code last_value} of identity/sequence columns, keyed by column name. The
   * default throws {@link UnsupportedOperationException}; validation skips tables whose writer does
   * not support it.
   */
  default Map<String, Long> sequenceLastValues(String table) {
    throw new UnsupportedOperationException("TargetWriter does not support sequence validation");
  }

  AdvisoryLock tryLock(long key);

  /** Session-level PostgreSQL advisory lock. */
  interface AdvisoryLock extends AutoCloseable {

    @Override
    void close();
  }
}
