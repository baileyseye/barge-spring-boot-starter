package io.github.baileyseye.migration.job;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

import io.github.baileyseye.migration.config.BargeMigrationProperties;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;

class MigrationAuditRepositoryTest {

  private final BargeMigrationProperties properties = new BargeMigrationProperties();
  private final MigrationAuditRepository repository =
    new MigrationAuditRepository(mock(JdbcTemplate.class), properties);

  @Test
  void keepsTheLegacyIndexNameForTheDefaultAuditTable() {
    assertThat(repository.statusIndexName()).isEqualTo("idx_migration_job_status");
  }

  @Test
  void derivesADistinctIndexNameForACustomAuditTable() {
    properties.getAudit().setTableName("custom_migration_job");

    assertThat(repository.statusIndexName()).isEqualTo("idx_custom_migration_job_status");
  }

  @Test
  void keepsTheIndexNameWithinThePostgresIdentifierLimit() {
    properties.getAudit().setTableName("x".repeat(55));

    assertThat(repository.statusIndexName()).hasSizeLessThanOrEqualTo(63);
  }
}
