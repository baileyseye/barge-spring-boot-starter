package io.github.baileyseye.migration.core.writer;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.baileyseye.migration.core.model.ColumnPlan;
import io.github.baileyseye.migration.core.model.TablePlan;
import java.io.Reader;
import java.math.BigDecimal;
import java.util.List;
import java.util.Map;
import javax.sql.rowset.serial.SerialBlob;
import javax.sql.rowset.serial.SerialClob;
import org.junit.jupiter.api.Test;

class CsvCopyReaderTest {

  private final CopyValueFormatter formatter = new CopyValueFormatter();

  @Test
  void streamsRowsAsCopyCsv() throws Exception {
    TablePlan plan = new TablePlan("t", "t", List.of(
      new ColumnPlan("id", "id", "bigint"),
      new ColumnPlan("txt", "txt", "text"),
      new ColumnPlan("num", "num", "numeric"),
      new ColumnPlan("flag", "flag", "boolean"),
      new ColumnPlan("bin", "bin", "bytea")
    ), null, null);

    Map<String, Object> row = new java.util.LinkedHashMap<>();
    row.put("id", 1L);
    row.put("txt", "a,b\"c\nd");
    row.put("num", new BigDecimal("12.30"));
    row.put("flag", 1);
    row.put("bin", new byte[]{1, 2, (byte) 255});

    String csv = readFully(new CsvCopyReader(plan, List.of(row), formatter), 3);

    assertThat(csv).isEqualTo("\"1\",\"a,b\"\"c\nd\",\"12.30\",\"true\",\"\\x0102ff\"\n");
  }

  @Test
  void streamsClobAndBlobContents() throws Exception {
    TablePlan plan = new TablePlan("t", "t", List.of(
      new ColumnPlan("txt", "txt", "text"),
      new ColumnPlan("bin", "bin", "bytea")
    ), null, null);

    Map<String, Object> row = new java.util.LinkedHashMap<>();
    row.put("txt", new SerialClob("line1\nline\"2".toCharArray()));
    row.put("bin", new SerialBlob(new byte[]{(byte) 0xDE, (byte) 0xAD, (byte) 0xBE, (byte) 0xEF}));

    String csv = readFully(new CsvCopyReader(plan, List.of(row), formatter), 5);

    assertThat(csv).isEqualTo("\"line1\nline\"\"2\",\"\\xdeadbeef\"\n");
  }

  @Test
  void nullsAreUnquotedAndEmptyStringsAreQuoted() throws Exception {
    TablePlan plan = new TablePlan("t", "t", List.of(
      new ColumnPlan("a", "a", "text"),
      new ColumnPlan("b", "b", "text")
    ), null, null);

    Map<String, Object> row = new java.util.LinkedHashMap<>();
    row.put("a", null);
    row.put("b", "");

    String csv = readFully(new CsvCopyReader(plan, List.of(row), formatter), 128);

    assertThat(csv).isEqualTo(",\"\"\n");
  }

  @Test
  void resolvesColumnsCaseInsensitively() throws Exception {
    TablePlan plan = new TablePlan("t", "t", List.of(
      new ColumnPlan("NAME", "name", "text")
    ), null, null);

    String csv = readFully(
      new CsvCopyReader(plan, List.of(Map.of("name", "alice")), formatter), 128);

    assertThat(csv).isEqualTo("\"alice\"\n");
  }

  private String readFully(Reader reader, int bufferSize) throws Exception {
    try (reader) {
      StringBuilder result = new StringBuilder();
      char[] buffer = new char[bufferSize];
      int count;

      while ((count = reader.read(buffer, 0, buffer.length)) != -1) {
        result.append(buffer, 0, count);
      }

      return result.toString();
    }
  }
}
