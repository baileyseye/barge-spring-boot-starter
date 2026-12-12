package io.github.baileyseye.migration.core.util;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;
import java.time.LocalDateTime;
import org.junit.jupiter.api.Test;

class TemporalValuesTest {

  @Test
  void roundsLocalTimestampsToTheNearestMicrosecond() {
    assertThat(TemporalValues.roundToMicros(LocalDateTime.of(2026, 1, 2, 3, 4, 5, 123_456_499)))
      .isEqualTo(LocalDateTime.of(2026, 1, 2, 3, 4, 5, 123_456_000));
    assertThat(TemporalValues.roundToMicros(LocalDateTime.of(2026, 1, 2, 3, 4, 5, 123_456_500)))
      .isEqualTo(LocalDateTime.of(2026, 1, 2, 3, 4, 5, 123_457_000));
  }

  @Test
  void roundsAcrossASecondBoundary() {
    assertThat(TemporalValues.roundToMicros(LocalDateTime.of(2026, 1, 2, 3, 4, 5, 999_999_999)))
      .isEqualTo(LocalDateTime.of(2026, 1, 2, 3, 4, 6, 0));
  }

  @Test
  void roundsInstantsToTheNearestMicrosecond() {
    assertThat(TemporalValues.roundToMicros(Instant.parse("2026-01-02T03:04:05.123456789Z")))
      .isEqualTo(Instant.parse("2026-01-02T03:04:05.123457Z"));
    assertThat(TemporalValues.roundToMicros(Instant.parse("2026-01-02T03:04:05.123456499Z")))
      .isEqualTo(Instant.parse("2026-01-02T03:04:05.123456Z"));
  }
}
