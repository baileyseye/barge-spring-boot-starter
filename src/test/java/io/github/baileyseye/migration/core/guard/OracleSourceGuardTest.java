package io.github.baileyseye.migration.core.guard;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import io.github.baileyseye.migration.config.BargeMigrationProperties;
import io.github.baileyseye.migration.core.exception.MigrationConfigurationException;
import io.github.baileyseye.migration.core.exception.MigrationConflictException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;

class OracleSourceGuardTest {

  private static final String FLASHBACK =
    "SELECT DBMS_FLASHBACK.GET_SYSTEM_CHANGE_NUMBER FROM dual";
  private static final String DATABASE = "SELECT CURRENT_SCN FROM V$DATABASE";

  private final JdbcTemplate jdbcTemplate = mock(JdbcTemplate.class);
  private final BargeMigrationProperties properties = new BargeMigrationProperties();
  private OracleSourceGuard guard;

  @BeforeEach
  void setUp() {
    properties.getSource().setUsername("APP");
    properties.getSourceGuard().setRequireIdle(false);
    guard = new OracleSourceGuard(jdbcTemplate, properties);
  }

  @Test
  void readsScnThroughDbmsFlashback() {
    when(jdbcTemplate.queryForObject(eq(FLASHBACK), eq(Long.class))).thenReturn(100L);

    assertThat(guard.capture().scn()).isEqualTo(100L);
  }

  @Test
  void fallsBackToDatabaseViewWhenFlashbackFails() {
    when(jdbcTemplate.queryForObject(eq(FLASHBACK), eq(Long.class)))
      .thenThrow(new IllegalStateException("no execute"));
    when(jdbcTemplate.queryForObject(eq(DATABASE), eq(Long.class))).thenReturn(200L);

    assertThat(guard.capture().scn()).isEqualTo(200L);
  }

  @Test
  void continuesWithNullScnWhenBothSourcesFailAndScnIsOptional() {
    when(jdbcTemplate.queryForObject(eq(FLASHBACK), eq(Long.class)))
      .thenThrow(new IllegalStateException("no execute"));
    when(jdbcTemplate.queryForObject(eq(DATABASE), eq(Long.class)))
      .thenThrow(new IllegalStateException("no select"));

    assertThat(guard.capture().scn()).isNull();
  }

  @Test
  void failsWhenScnChangesDuringTheLoadByDefault() {
    when(jdbcTemplate.queryForObject(eq(FLASHBACK), eq(Long.class))).thenReturn(101L);

    assertThatThrownBy(() -> guard.verify(new OracleSourceGuard.Snapshot(0, 100L)))
      .isInstanceOf(MigrationConflictException.class)
      .hasMessageContaining("SCN changed");
  }

  @Test
  void failsWhenScnIsRequired() {
    properties.getSourceGuard().setRequireScn(true);
    when(jdbcTemplate.queryForObject(eq(FLASHBACK), eq(Long.class)))
      .thenThrow(new IllegalStateException("no execute"));
    when(jdbcTemplate.queryForObject(eq(DATABASE), eq(Long.class)))
      .thenThrow(new IllegalStateException("no select"));

    assertThatThrownBy(() -> guard.capture())
      .isInstanceOf(MigrationConfigurationException.class)
      .hasMessageContaining("CURRENT_SCN");
  }
}
