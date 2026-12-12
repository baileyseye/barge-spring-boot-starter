package io.github.baileyseye.migration.config;

import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;

import io.github.baileyseye.migration.job.MigrationAuditRepository;
import java.time.Duration;
import org.junit.jupiter.api.Test;

class MigrationAuditBootstrapTest {

  private final MigrationAuditRepository repository = mock(MigrationAuditRepository.class);

  @Test
  void createsTheAuditTableAndRecoversStaleJobs() {
    BargeMigrationProperties properties = new BargeMigrationProperties();
    properties.getAudit().setStaleAfter(Duration.ofHours(2));

    new MigrationAuditBootstrap(repository, properties).run(null);

    verify(repository).ensureTable();
    verify(repository).recoverStaleJobs(Duration.ofHours(2));
  }
}
