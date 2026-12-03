package io.github.baileyseye.migration.core.load;

import java.util.ArrayList;
import java.util.List;

/**
 * Splits an inclusive numeric key range into a bounded number of non-overlapping ranges.
 *
 * <p>The result covers {@code [minimum, maximum]} without gaps and without overlaps. When the span
 * is smaller than the requested worker count, at most one range per key is produced.
 */
final class RangeSplitter {

  private RangeSplitter() {
  }

  static List<Range> split(long minimum, long maximum, int workers) {
    if (minimum > maximum) {
      return List.of();
    }

    if (minimum == maximum || workers <= 1) {
      return List.of(new Range(minimum, maximum));
    }

    long span = maximum - minimum;
    long count = Math.min(workers, Math.max(span + 1, 1));
    long step = Math.max(span / count + 1, 1);
    List<Range> ranges = new ArrayList<>();

    long from = minimum;

    for (int index = 0; index < count && from <= maximum; index++) {
      long to = index == count - 1 ? maximum : Math.min(from + step - 1, maximum);

      if (to < from) {
        to = maximum;
      }

      ranges.add(new Range(from, to));
      from = to + 1;
    }

    return ranges;
  }
}
