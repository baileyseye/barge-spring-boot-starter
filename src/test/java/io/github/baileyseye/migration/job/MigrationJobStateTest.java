package io.github.baileyseye.migration.job;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

class MigrationJobStateTest {

  @Test
  void keepsRowsLoadedMonotonic() {
    MigrationJobState state = new MigrationJobState("job", "initial-load", null);
    state.progress("users", 10);
    state.progress("users", 5);

    assertThat(state.getRowsLoaded()).isEqualTo(10);
  }
}
