package io.github.baileyseye.migration.core.load;

import java.math.BigInteger;
import java.util.ArrayList;
import java.util.List;

/**
 * Splits an inclusive numeric key range into a bounded number of non-overlapping ranges.
 *
 * <p>The result covers {@code [minimum, maximum]} without gaps and without overlaps. When the span
 * is smaller than the requested worker count, at most one range per key is produced. Arithmetic is
 * performed with {@link BigInteger} so ranges near {@link Long#MIN_VALUE} and {@link Long#MAX_VALUE}
 * cannot overflow.
 */
final class RangeSplitter {

  private static final BigInteger ONE = BigInteger.ONE;

  private RangeSplitter() {
  }

  static List<Range> split(long minimum, long maximum, int workers) {
    if (minimum > maximum) {
      return List.of();
    }

    if (minimum == maximum || workers <= 1) {
      return List.of(new Range(minimum, maximum));
    }

    BigInteger minimumValue = BigInteger.valueOf(minimum);
    BigInteger maximumValue = BigInteger.valueOf(maximum);
    BigInteger span = maximumValue.subtract(minimumValue);
    long count = span.add(ONE).min(BigInteger.valueOf(workers)).longValueExact();
    BigInteger step = span.divide(BigInteger.valueOf(count)).add(ONE);
    List<Range> ranges = new ArrayList<>((int) count);
    BigInteger from = minimumValue;

    for (long index = 0; index < count && from.compareTo(maximumValue) <= 0; index++) {
      BigInteger to = index == count - 1
        ? maximumValue
        : from.add(step).subtract(ONE).min(maximumValue);

      ranges.add(new Range(from.longValueExact(), to.longValueExact()));
      from = to.add(ONE);
    }

    return ranges;
  }
}
