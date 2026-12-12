package io.github.baileyseye.migration.core.writer;

import io.github.baileyseye.migration.core.model.ColumnMetadata;
import io.github.baileyseye.migration.core.model.PrimaryKeyMetadata;
import io.github.baileyseye.migration.core.model.TablePlan;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalLong;

/** Target writer SPI. Replace the default bean to use a different PostgreSQL access strategy. */
public interface TargetWriter {

  List<String> listTables();

  List<ColumnMetadata> listColumns(String table);

  Optional<PrimaryKeyMetadata> primaryKey(String table);

  List<String> referencedTables(String table);

  long countRows(String table);

  boolean isEmpty(String table);

  /**
   * Returns the maximum key in the table, or empty when the table has no non-null keys.
   */
  OptionalLong maxKey(String table, String column);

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
   * Returns the maximum key inside {@code [from, to]}, or empty when the range has no non-null
   * keys. The default throws {@link UnsupportedOperationException}; writers that return
   * {@code true} from {@link #supportsRangeResume()} must override it.
   */
  default OptionalLong maxKeyBetween(String table, String column, long from, long to) {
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

  /**
   * Returns the number of non-null keys inside {@code (fromExclusive, toInclusive]}. A {@code null}
   * lower bound means that the range has no lower bound. The default returns empty, which means
   * that chunk retries cannot be reconciled and should not be repeated blindly.
   *
   * @since 0.4.0
   */
  default OptionalLong countKeysBetween(
    String table,
    String column,
    Long fromExclusive,
    long toInclusive) {
    return OptionalLong.empty();
  }

  /**
   * Returns whether the writer can safely reconcile a retried chunk by counting rows that the
   * previous attempt may have committed. The default is {@code false}; PostgreSQL implementations
   * override it together with {@link #countKeysBetween(String, String, Long, long)}.
   *
   * @since 0.4.0
   */
  default boolean supportsChunkReconciliation() {
    return false;
  }

  AdvisoryLock tryLock(long key);

  /** Session-level PostgreSQL advisory lock. */
  interface AdvisoryLock extends AutoCloseable {

    /**
     * Verifies that the lock is still held. The PostgreSQL writer reconnects and re-acquires a
     * lost session-level lock, or fails the job when another instance took it. The default is a
     * no-op so third-party writers remain source-compatible.
     */
    default void verify() {
    }

    @Override
    void close();
  }
}
