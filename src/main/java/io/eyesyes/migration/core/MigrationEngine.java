package io.eyesyes.migration.core;

import io.eyesyes.migration.config.EyesYesMigrationProperties;
import io.eyesyes.migration.core.exception.MigrationCancelledException;
import io.eyesyes.migration.core.exception.MigrationConfigurationException;
import io.eyesyes.migration.core.exception.MigrationConflictException;
import io.eyesyes.migration.core.exception.MigrationValidationException;
import io.eyesyes.migration.core.model.MigrationReport;
import io.eyesyes.migration.core.model.TablePlan;
import io.eyesyes.migration.core.model.TableReport;
import io.eyesyes.migration.core.model.ValidationResult;
import io.eyesyes.migration.core.plan.TablePlanner;
import io.eyesyes.migration.core.reader.RowReader;
import io.eyesyes.migration.core.retry.ChunkRetryExecutor;
import io.eyesyes.migration.core.validate.MigrationValidator;
import io.eyesyes.migration.core.writer.TargetWriter;
import io.eyesyes.migration.job.MigrationAuditRepository;
import io.eyesyes.migration.job.MigrationJobState;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.atomic.AtomicLong;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Executes a table migration.
 *
 * <p>The engine is stateless apart from in-flight job state; it is safe to reuse between runs.
 */
public class MigrationEngine {

  private static final Logger log = LoggerFactory.getLogger(MigrationEngine.class);

  private final EyesYesMigrationProperties properties;
  private final TablePlanner planner;
  private final RowReader rowReader;
  private final TargetWriter targetWriter;
  private final MigrationValidator validator;
  private final MigrationAuditRepository auditRepository;
  private final ChunkRetryExecutor retryExecutor;
  private final TransactionTemplate targetTransactionTemplate;

  public MigrationEngine(
    EyesYesMigrationProperties properties,
    TablePlanner planner,
    RowReader rowReader,
    TargetWriter targetWriter,
    MigrationValidator validator,
    MigrationAuditRepository auditRepository,
    ChunkRetryExecutor retryExecutor,
    TransactionTemplate targetTransactionTemplate
  ) {
    this.properties = properties;
    this.planner = planner;
    this.rowReader = rowReader;
    this.targetWriter = targetWriter;
    this.validator = validator;
    this.auditRepository = auditRepository;
    this.retryExecutor = retryExecutor;
    this.targetTransactionTemplate = targetTransactionTemplate;
  }

  public MigrationReport migrate(
    String jobId,
    String requestedTable,
    MigrationJobState state
  ) {
    String mode = mode();
    Instant startedAt = Instant.now();
    TargetWriter.AdvisoryLock lock = acquireLock();

    try {
      state.phase("PLANNING");
      List<TablePlan> plans = planner.buildPlans(requestedTable);
      state.tablesTotal(plans.size());

      if (plans.isEmpty()) {
        return new MigrationReport(jobId, mode, "SUCCEEDED", startedAt, Instant.now(), 0, true,
          List.of(), null);
      }

      prepareTarget(plans, mode);

      AtomicLong totalRows = new AtomicLong();
      List<TableReport> tableReports = new ArrayList<>(plans.size());

      for (TablePlan plan : plans) {
        state.checkCancelled();
        state.phase("LOADING");
        tableReports.add(loadTable(jobId, plan, mode, state, totalRows));
        targetWriter.restartSequences(plan.targetTable());

        if (properties.isAnalyzeAfterLoad()) {
          targetWriter.analyze(plan.targetTable());
        }

        state.tableCompleted();
      }

      boolean validated = validate(plans, state);
      MigrationReport report = new MigrationReport(
        jobId, mode, "SUCCEEDED", startedAt, Instant.now(), totalRows.get(), validated,
        tableReports, null);
      log.info("Migration job {} finished: {} rows across {} tables", jobId, totalRows.get(), plans.size());
      return report;
    } finally {
      if (lock != null) {
        lock.close();
      }
    }
  }

  private TableReport loadTable(
    String jobId,
    TablePlan plan,
    String mode,
    MigrationJobState state,
    AtomicLong totalRows
  ) {
    long started = System.currentTimeMillis();
    AtomicLong tableRows = new AtomicLong();
    Long afterKey = null;

    if (plan.keyset() && properties.isResumeEnabled()) {
      long max = targetWriter.maxKey(plan.targetTable(), plan.targetKeyColumn());
      afterKey = max == Long.MIN_VALUE ? null : max;

      if (afterKey != null) {
        log.info("Resuming table {} after key {}", plan.targetTable(), afterKey);
      }
    }

    state.progress(plan.targetTable(), totalRows.get());
    auditRepository.updateProgress(jobId, plan.targetTable(), state.getTablesTotal() == null ? 0
      : state.getTablesTotal(), state.getTablesCompleted(), totalRows.get());

    rowReader.forEachChunk(
      plan.sourceTable(),
      plan.sourceColumns(),
      plan.sourceKeyColumn(),
      afterKey,
      properties.getChunkSize(),
      chunk -> {
        state.checkCancelled();
        retryExecutor.execute("chunk of " + plan.targetTable(), () ->
          targetTransactionTemplate.executeWithoutResult(ignored ->
            targetWriter.write(plan, chunk.rows(), mode)));

        long tableTotal = tableRows.addAndGet(chunk.rows().size());
        long overall = totalRows.get() + tableTotal;
        state.progress(plan.targetTable(), overall);
        auditRepository.updateProgress(jobId, plan.targetTable(),
          state.getTablesTotal() == null ? 0 : state.getTablesTotal(),
          state.getTablesCompleted(), overall);
      });

    long loaded = tableRows.get();
    totalRows.addAndGet(loaded);
    long duration = System.currentTimeMillis() - started;
    log.info("Table {} loaded: {} rows in {} ms", plan.targetTable(), loaded, duration);
    return TableReport.succeeded(plan.targetTable(), loaded, duration);
  }

  private void prepareTarget(List<TablePlan> plans, String mode) {
    boolean truncate = properties.isTruncateBeforeLoad();
    boolean resume = properties.isResumeEnabled();

    if (truncate && resume) {
      throw new MigrationConfigurationException(
        "truncate-before-load and resume-enabled cannot be enabled at the same time");
    }

    if (truncate) {
      List<String> tables = new ArrayList<>(plans.stream().map(TablePlan::targetTable).toList());
      java.util.Collections.reverse(tables);
      log.warn("Truncating target tables before load: {}", tables);
      targetWriter.truncate(tables);
      return;
    }

    if ("mirror".equals(mode)) {
      return;
    }

    for (TablePlan plan : plans) {
      boolean empty = targetWriter.isEmpty(plan.targetTable());

      if (!empty && !resume) {
        throw new MigrationConflictException("Target table '" + plan.targetTable()
          + "' is not empty. Enable truncate-before-load, enable resume-enabled, "
          + "clean the table manually or use mode=mirror.");
      }

      if (!empty && resume && !plan.keyset()) {
        throw new MigrationConflictException("Target table '" + plan.targetTable()
          + "' cannot be resumed because the source has no single numeric primary key");
      }
    }
  }

  private boolean validate(List<TablePlan> plans, MigrationJobState state) {
    if (!properties.isValidateAfterLoad()) {
      return false;
    }

    state.phase("VALIDATING");
    List<ValidationResult> results = validator.validate(plans);
    List<ValidationResult> mismatches = results.stream().filter(result -> !result.matches()).toList();

    if (mismatches.isEmpty()) {
      log.info("Validation passed for {} tables", results.size());
      return true;
    }

    String details = mismatches.stream()
      .map(result -> result.table() + " source=" + result.sourceRows() + " target=" + result.targetRows())
      .reduce((left, right) -> left + "; " + right)
      .orElse("");

    if (properties.isFailOnValidationMismatch()) {
      throw new MigrationValidationException("Row count validation failed: " + details, results);
    }

    log.warn("Row count validation mismatches: {}", details);
    return false;
  }

  private TargetWriter.AdvisoryLock acquireLock() {
    if (!properties.getLock().isEnabled()) {
      return null;
    }

    TargetWriter.AdvisoryLock lock = targetWriter.tryLock(properties.getLock().getKey());

    if (lock == null) {
      throw new MigrationConflictException(
        "Another migration is already running (PostgreSQL advisory lock is held)");
    }

    return lock;
  }

  private String mode() {
    String configured = properties.getMode();

    if (configured == null || configured.isBlank()) {
      return "initial-load";
    }

    String normalized = configured.trim().toLowerCase(Locale.ROOT);

    if (!"initial-load".equals(normalized) && !"mirror".equals(normalized)) {
      throw new MigrationConfigurationException(
        "Unsupported eyesyes.migration.mode='" + configured + "'. Use initial-load or mirror.");
    }

    return normalized;
  }
}
