package io.github.baileyseye.migration.health;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import org.junit.jupiter.api.Test;
import org.springframework.boot.health.contributor.Health;
import org.springframework.boot.health.contributor.Status;
import org.springframework.jdbc.core.JdbcTemplate;

class MigrationHealthIndicatorTest {

  private final JdbcTemplate source = mock(JdbcTemplate.class);
  private final JdbcTemplate target = mock(JdbcTemplate.class);
  private final MigrationHealthIndicator indicator = new MigrationHealthIndicator(source, target);

  @Test
  void upWhenBothDatabasesRespond() {
    when(source.queryForObject("SELECT 1 FROM DUAL", Integer.class)).thenReturn(1);
    when(target.queryForObject("SELECT 1", Integer.class)).thenReturn(1);

    Health health = indicator.health();

    assertThat(health.getStatus()).isEqualTo(Status.UP);
    assertThat(health.getDetails()).containsEntry("oracle", "UP");
    assertThat(health.getDetails()).containsEntry("postgres", "UP");
  }

  @Test
  void downWhenSourceFails() {
    when(source.queryForObject("SELECT 1 FROM DUAL", Integer.class))
      .thenThrow(new IllegalStateException("oracle down"));

    Health health = indicator.health();

    assertThat(health.getStatus()).isEqualTo(Status.DOWN);
    assertThat(health.getDetails()).containsEntry("oracle", "DOWN");
  }

  @Test
  void downWhenTargetFails() {
    when(source.queryForObject("SELECT 1 FROM DUAL", Integer.class)).thenReturn(1);
    when(target.queryForObject("SELECT 1", Integer.class))
      .thenThrow(new IllegalStateException("postgres down"));

    Health health = indicator.health();

    assertThat(health.getStatus()).isEqualTo(Status.DOWN);
    assertThat(health.getDetails()).containsEntry("oracle", "UP");
    assertThat(health.getDetails()).containsEntry("postgres", "DOWN");
  }
}
