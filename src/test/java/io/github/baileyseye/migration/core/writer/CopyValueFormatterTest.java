package io.github.baileyseye.migration.core.writer;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.github.baileyseye.migration.core.exception.MigrationException;
import java.math.BigDecimal;
import java.sql.Timestamp;
import java.time.LocalDateTime;
import org.junit.jupiter.api.Test;

class CopyValueFormatterTest {

  private final CopyValueFormatter formatter = new CopyValueFormatter();

  @Test
  void nullBecomesAnEmptyCopyField() {
    assertThat(formatter.format(null, "text")).isEmpty();
  }

  @Test
  void stringsAreQuotedAndEscaped() {
    assertThat(formatter.format("a,b\"c\nd", "text")).isEqualTo("\"a,b\"\"c\nd\"");
  }

  @Test
  void numbersKeepTheirPlainRepresentation() {
    assertThat(formatter.format(new BigDecimal("1234567890.1000"), "numeric"))
      .isEqualTo("\"1234567890.1000\"");
  }

  @Test
  void datesAreFormattedAsTimestamps() {
    LocalDateTime value = LocalDateTime.of(2026, 1, 2, 3, 4, 5);

    assertThat(formatter.format(Timestamp.valueOf(value), "timestamp"))
      .isEqualTo("\"2026-01-02 03:04:05.0\"");
  }

  @Test
  void timestampNanosecondsArePreserved() {
    LocalDateTime value = LocalDateTime.of(2026, 1, 2, 3, 4, 5, 123_456_000);

    assertThat(formatter.format(Timestamp.valueOf(value), "timestamp"))
      .isEqualTo("\"2026-01-02 03:04:05.123456\"");
  }

  @Test
  void booleansAcceptOracleNumericFlags() {
    assertThat(formatter.format(1, "boolean")).isEqualTo("\"true\"");
    assertThat(formatter.format(0, "bool")).isEqualTo("\"false\"");
    assertThat(formatter.format("Y", "boolean")).isEqualTo("\"true\"");
    assertThat(formatter.format("T", "boolean")).isEqualTo("\"true\"");
    assertThat(formatter.format("F", "boolean")).isEqualTo("\"false\"");
    assertThat(formatter.format("YES", "boolean")).isEqualTo("\"true\"");
    assertThat(formatter.format("NO", "boolean")).isEqualTo("\"false\"");
  }

  @Test
  void numericBooleansUseTheWholeValueInsteadOfIntValue() {
    assertThat(formatter.format(0.5d, "boolean")).isEqualTo("\"true\"");
    assertThat(formatter.format(4_294_967_296L, "boolean")).isEqualTo("\"true\"");
    assertThat(formatter.format(new BigDecimal("0.0000000001"), "boolean")).isEqualTo("\"true\"");
    assertThat(formatter.format(-1, "boolean")).isEqualTo("\"true\"");
    assertThat(formatter.format(-0.0d, "boolean")).isEqualTo("\"false\"");
    assertThat(formatter.format(Double.POSITIVE_INFINITY, "boolean")).isEqualTo("\"true\"");
    assertThat(formatter.toJdbcValue(0.5d, "boolean")).isEqualTo(Boolean.TRUE);
  }

  @Test
  void nanCannotBeConvertedToBoolean() {
    assertThatThrownBy(() -> formatter.format(Double.NaN, "boolean"))
      .isInstanceOf(MigrationException.class)
      .hasMessageContaining("NaN");
  }

  @Test
  void jdbcValuesConvertOracleNumericFlagsForBooleanColumns() {
    assertThat(formatter.toJdbcValue(1, "boolean")).isEqualTo(Boolean.TRUE);
    assertThat(formatter.toJdbcValue(BigDecimal.ZERO, "bool")).isEqualTo(Boolean.FALSE);
    assertThat(formatter.toJdbcValue("anything", "text")).isEqualTo("anything");
    assertThat(formatter.toJdbcValue(null, "boolean")).isNull();
  }

  @Test
  void binaryValuesUsePostgresHexFormat() {
    assertThat(formatter.format(new byte[]{1, 2, (byte) 255}, "bytea")).isEqualTo("\"\\x0102ff\"");
  }

  @Test
  void invalidBooleanIsRejected() {
    assertThatThrownBy(() -> formatter.format("maybe", "boolean"))
      .isInstanceOf(MigrationException.class);
  }
}
