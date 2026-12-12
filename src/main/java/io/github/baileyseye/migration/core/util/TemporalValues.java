package io.github.baileyseye.migration.core.util;

import java.time.Instant;
import java.time.LocalDateTime;

/**
 * Normalizes temporal values to the precision PostgreSQL can store.
 *
 * <p>PostgreSQL timestamp types keep microseconds, while Oracle can return nanoseconds. Validation
 * must compare the values at the target precision; otherwise a successfully loaded value looks like
 * a mismatch because PostgreSQL rounded it.
 *
 * @since 0.4.0
 */
public final class TemporalValues {

  private static final long NANOS_PER_MICRO = 1_000L;
  private static final long HALF_MICRO = NANOS_PER_MICRO / 2;

  private TemporalValues() {
  }

  /** Rounds a local timestamp to microseconds using the same half-up rule as PostgreSQL. */
  public static LocalDateTime roundToMicros(LocalDateTime value) {
    long micros = (value.getNano() + HALF_MICRO) / NANOS_PER_MICRO;

    return value.withNano(0).plusNanos(micros * NANOS_PER_MICRO);
  }

  /** Rounds an instant to microseconds using the same half-up rule as PostgreSQL. */
  public static Instant roundToMicros(Instant value) {
    long micros = (value.getNano() + HALF_MICRO) / NANOS_PER_MICRO;

    return Instant.ofEpochSecond(value.getEpochSecond(), 0)
      .plusNanos(micros * NANOS_PER_MICRO);
  }
}
