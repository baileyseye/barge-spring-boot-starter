package io.github.baileyseye.migration.core.load;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import org.junit.jupiter.api.Test;

class RangeSplitterTest {

  @Test
  void singleKeyProducesOneRange() {
    assertThat(RangeSplitter.split(42, 42, 4))
      .containsExactly(new Range(42, 42));
  }

  @Test
  void workersAboveOneKeepTheWholeRangeWhenSpanIsZero() {
    assertThat(RangeSplitter.split(7, 7, 1))
      .containsExactly(new Range(7, 7));
  }

  @Test
  void spanSmallerThanWorkersProducesOneRangePerKey() {
    List<Range> ranges = RangeSplitter.split(1, 3, 8);

    assertThat(ranges).containsExactly(new Range(1, 1), new Range(2, 2), new Range(3, 3));
  }

  @Test
  void largeSpanIsSplitIntoNonOverlappingRangesWithoutHoles() {
    List<Range> ranges = RangeSplitter.split(1, 20_000, 4);

    assertThat(ranges).hasSize(4);
    assertThat(ranges.get(0).from()).isEqualTo(1);
    assertThat(ranges.get(ranges.size() - 1).to()).isEqualTo(20_000);

    for (int index = 1; index < ranges.size(); index++) {
      assertThat(ranges.get(index).from()).isEqualTo(ranges.get(index - 1).to() + 1);
    }
  }

  @Test
  void everyRangeHasFromNotGreaterThanTo() {
    for (Range range : RangeSplitter.split(0, 1_000_000, 7)) {
      assertThat(range.from()).isLessThanOrEqualTo(range.to());
    }
  }

  @Test
  void invertedRangeIsEmpty() {
    assertThat(RangeSplitter.split(10, 1, 4)).isEmpty();
  }

  @Test
  void preservesTheMinimumKeyWhenItIsTheOnlyValue() {
    assertThat(RangeSplitter.split(Long.MIN_VALUE, Long.MIN_VALUE, 4))
      .containsExactly(new Range(Long.MIN_VALUE, Long.MIN_VALUE));
  }

  @Test
  void splitsNearLongMaxWithoutOverflowOrOverlap() {
    List<Range> ranges = RangeSplitter.split(Long.MAX_VALUE - 5, Long.MAX_VALUE, 4);

    assertThat(ranges).isNotEmpty();
    assertThat(ranges.get(0).from()).isEqualTo(Long.MAX_VALUE - 5);
    assertThat(ranges.get(ranges.size() - 1).to()).isEqualTo(Long.MAX_VALUE);

    for (int index = 1; index < ranges.size(); index++) {
      assertThat(ranges.get(index).from()).isEqualTo(ranges.get(index - 1).to() + 1);
    }

    assertThat(ranges).noneMatch(range ->
      range.from() == Long.MIN_VALUE && range.to() == Long.MAX_VALUE);
  }

  @Test
  void splitsTheWholeLongRangeWithoutOverflow() {
    List<Range> ranges = RangeSplitter.split(Long.MIN_VALUE, Long.MAX_VALUE, 4);

    assertThat(ranges).hasSize(4);
    assertThat(ranges.get(0).from()).isEqualTo(Long.MIN_VALUE);
    assertThat(ranges.get(ranges.size() - 1).to()).isEqualTo(Long.MAX_VALUE);

    for (int index = 1; index < ranges.size(); index++) {
      assertThat(ranges.get(index).from()).isEqualTo(ranges.get(index - 1).to() + 1);
    }
  }
}
