package io.github.baileyseye.migration.core.util;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.Test;

class JsonCanonicalizerTest {

  @Test
  void ignoresWhitespaceAndObjectKeyOrder() {
    String left = "{\"b\":1,\"a\":[true, null, \"x\"]}";
    String right = "{\n  \"a\" : [ true, null, \"x\" ], \"b\" : 1.00\n}";

    assertThat(JsonCanonicalizer.canonicalize(left))
      .isEqualTo(JsonCanonicalizer.canonicalize(right))
      .isEqualTo("{\"a\":[true,null,\"x\"],\"b\":1}");
  }

  @Test
  void normalizesNumbersAndEscapes() {
    assertThat(JsonCanonicalizer.canonicalize("{\"n\":1e2,\"z\":-0,\"s\":\"a\\\"b\\n\"}"))
      .isEqualTo("{\"n\":100,\"s\":\"a\\\"b\\n\",\"z\":0}");
  }

  @Test
  void rejectsInvalidJson() {
    assertThatThrownBy(() -> JsonCanonicalizer.canonicalize("{\"a\":}"))
      .isInstanceOf(IllegalArgumentException.class)
      .hasMessageContaining("position");
  }
}
