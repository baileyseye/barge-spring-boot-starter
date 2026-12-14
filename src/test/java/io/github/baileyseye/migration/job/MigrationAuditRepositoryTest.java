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

  @Test
  void redactsCopyValuesAndTruncatesAuditErrors() {
    String error = "ERROR: invalid input syntax\nWHERE: COPY app_users, line 1, column name: \"secret value\"";
    String sanitized = MigrationAuditRepository.sanitizeError(error);

    assertThat(sanitized).contains("column name: [redacted]").doesNotContain("secret value");

    String longError = MigrationAuditRepository.sanitizeError("x".repeat(5_000));
    assertThat(longError).hasSizeLessThan(4_100).endsWith("[truncated]");
  }
}
