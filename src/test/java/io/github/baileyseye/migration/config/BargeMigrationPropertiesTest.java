package io.github.baileyseye.migration.config;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.github.baileyseye.migration.core.exception.MigrationConfigurationException;
import org.junit.jupiter.api.Test;

class BargeMigrationPropertiesTest {

  @Test
  void productionSafetyDefaultsAreEnabled() {
    BargeMigrationProperties properties = new BargeMigrationProperties();

    assertThat(properties.isValidateAfterLoad()).isTrue();
    assertThat(properties.isValidateChecksums()).isTrue();
    assertThat(properties.isFailOnValidationMismatch()).isTrue();
    assertThat(properties.isAnalyzeAfterLoad()).isTrue();

    assertThat(properties.getSourceGuard().isEnabled()).isTrue();
    assertThat(properties.getSourceGuard().isRequireIdle()).isTrue();
    assertThat(properties.getSourceGuard().isCaptureScn()).isTrue();
    assertThat(properties.getSourceGuard().isFailOnScnChange()).isTrue();
    assertThat(properties.getSourceGuard().isRequireScn()).isFalse();
    assertThat(properties.isFailOnMissingTargetTable()).isTrue();
    assertThat(properties.isFailOnMissingTargetColumn()).isTrue();
    assertThat(properties.isFailOnUnmappedTargetColumn()).isFalse();
    assertThat(properties.isFailOnEmptyPlan()).isTrue();
    assertThat(properties.isAllowTimestampPrecisionLoss()).isFalse();
    assertThat(properties.isAllowLossyTypeMapping()).isFalse();
    assertThat(properties.getTableParallelism()).isEqualTo(1);

    assertThat(properties.getPreLoadSql()).isNull();
    assertThat(properties.getPostLoadSql()).isNull();
    assertThat(properties.getTableMapping()).isEmpty();
    assertThat(properties.getColumnMapping()).isEmpty();
    assertThat(properties.getRangeParallelism()).isEqualTo(1);
    assertThat(properties.getRangeLoadTimeoutSeconds()).isZero();
    assertThat(properties.isVacuumAfterLoad()).isFalse();
    assertThat(properties.isValidateSequences()).isTrue();
    assertThat(properties.isValidateDistinctCounts()).isTrue();
    assertThat(properties.getMaxLobPageBytes()).isEqualTo(64L * 1024 * 1024);

    assertThat(properties.isTruncateBeforeLoad()).isFalse();
    assertThat(properties.isResumeEnabled()).isFalse();
    assertThat(properties.isReloadNonResumableTables()).isFalse();
    assertThat(properties.getParallelism()).isEqualTo(1);

    assertThat(properties.getBootstrap().isEnabled()).isTrue();
    assertThat(properties.getAudit().getTableName()).isEqualTo("migration_job");
    assertThat(properties.getAudit().isRecoverStaleJobs()).isTrue();
    assertThat(properties.getAudit().getStaleAfter()).isEqualTo(java.time.Duration.ofHours(24));
    assertThat(properties.getAudit().getHeartbeatInterval())
      .isEqualTo(java.time.Duration.ofSeconds(30));
    assertThat(properties.getLock().isEnabled()).isTrue();
    assertThat(properties.getRunOnStartup().isEnabled()).isFalse();
  }

  @Test
  void rejectsInvalidChunkSize() {
    BargeMigrationProperties properties = new BargeMigrationProperties();
    properties.setChunkSize(0);

    assertThatThrownBy(properties::afterPropertiesSet)
      .isInstanceOf(MigrationConfigurationException.class)
      .hasMessageContaining("chunk-size");
  }

  @Test
  void rejectsBlankAuditTableName() {
    BargeMigrationProperties properties = new BargeMigrationProperties();
    properties.getAudit().setTableName(" ");

    assertThatThrownBy(properties::afterPropertiesSet)
      .isInstanceOf(MigrationConfigurationException.class)
      .hasMessageContaining("audit.table-name");
  }

  @Test
  void rejectsConflictingTruncateAndResume() {
    BargeMigrationProperties properties = new BargeMigrationProperties();
    properties.setTruncateBeforeLoad(true);
    properties.setResumeEnabled(true);

    assertThatThrownBy(properties::afterPropertiesSet)
      .isInstanceOf(MigrationConfigurationException.class)
      .hasMessageContaining("truncate-before-load");
  }

  @Test
  void rejectsNonPositiveRangeParallelism() {
    BargeMigrationProperties properties = new BargeMigrationProperties();
    properties.setRangeParallelism(0);

    assertThatThrownBy(properties::afterPropertiesSet)
      .isInstanceOf(MigrationConfigurationException.class)
      .hasMessageContaining("range-parallelism");
  }

  @Test
  void rejectsNegativeRangeLoadTimeout() {
    BargeMigrationProperties properties = new BargeMigrationProperties();
    properties.setRangeLoadTimeoutSeconds(-1);

    assertThatThrownBy(properties::afterPropertiesSet)
      .isInstanceOf(MigrationConfigurationException.class)
      .hasMessageContaining("range-load-timeout-seconds");
  }

  @Test
  void rejectsNegativeLobPageBudget() {
    BargeMigrationProperties properties = new BargeMigrationProperties();
    properties.setMaxLobPageBytes(-1);

    assertThatThrownBy(properties::afterPropertiesSet)
      .isInstanceOf(MigrationConfigurationException.class)
      .hasMessageContaining("max-lob-page-bytes");
  }

  @Test
  void rejectsNegativeHeartbeatInterval() {
    BargeMigrationProperties properties = new BargeMigrationProperties();
    properties.getAudit().setHeartbeatInterval(java.time.Duration.ofSeconds(-1));

    assertThatThrownBy(properties::afterPropertiesSet)
      .isInstanceOf(MigrationConfigurationException.class)
      .hasMessageContaining("heartbeat-interval");
  }

  @Test
  void rejectsNegativeStaleAfter() {
    BargeMigrationProperties properties = new BargeMigrationProperties();
    properties.getAudit().setStaleAfter(java.time.Duration.ofSeconds(-1));

    assertThatThrownBy(properties::afterPropertiesSet)
      .isInstanceOf(MigrationConfigurationException.class)
      .hasMessageContaining("stale-after");
  }

  @Test
  void rejectsRangeParallelismBeyondADedicatedTargetPool() {
    BargeMigrationProperties properties = new BargeMigrationProperties();
    properties.getTarget().setUrl("jdbc:postgresql://localhost:5432/app");
    properties.getTarget().setMaxPoolSize(4);
    properties.setRangeParallelism(4);

    assertThatThrownBy(properties::afterPropertiesSet)
      .isInstanceOf(MigrationConfigurationException.class)
      .hasMessageContaining("target.max-pool-size");
  }

  @Test
  void acceptsRangeParallelismThatFitsThePools() {
    BargeMigrationProperties properties = new BargeMigrationProperties();
    properties.getTarget().setUrl("jdbc:postgresql://localhost:5432/app");
    properties.getTarget().setMaxPoolSize(5);
    properties.getSource().setMaxPoolSize(5);
    properties.setRangeParallelism(4);

    properties.afterPropertiesSet();
  }

  @Test
  void rejectsInvalidTableParallelism() {
    BargeMigrationProperties properties = new BargeMigrationProperties();
    properties.setTableParallelism(0);

    assertThatThrownBy(properties::afterPropertiesSet)
      .isInstanceOf(MigrationConfigurationException.class)
      .hasMessageContaining("table-parallelism");
  }

  @Test
  void rejectsTableParallelismBeyondThePools() {
    BargeMigrationProperties properties = new BargeMigrationProperties();
    properties.getTarget().setUrl("jdbc:postgresql://localhost:5432/app");
    properties.getTarget().setMaxPoolSize(10);
    properties.getSource().setMaxPoolSize(2);
    properties.setTableParallelism(3);

    assertThatThrownBy(properties::afterPropertiesSet)
      .isInstanceOf(MigrationConfigurationException.class)
      .hasMessageContaining("table-parallelism");
  }

  @Test
  void rejectsRangeParallelismBeyondTheSourcePool() {
    BargeMigrationProperties properties = new BargeMigrationProperties();
    properties.getTarget().setUrl("jdbc:postgresql://localhost:5432/app");
    properties.getTarget().setMaxPoolSize(10);
    properties.getSource().setMaxPoolSize(3);
    properties.setRangeParallelism(4);

    assertThatThrownBy(properties::afterPropertiesSet)
      .isInstanceOf(MigrationConfigurationException.class)
      .hasMessageContaining("source.max-pool-size");
  }

  @Test
  void skipsPoolValidationForASharedDataSource() {
    BargeMigrationProperties properties = new BargeMigrationProperties();
    properties.getTarget().setMaxPoolSize(1);
    properties.getSource().setMaxPoolSize(1);
    properties.setRangeParallelism(4);

    properties.afterPropertiesSet();
  }
}
