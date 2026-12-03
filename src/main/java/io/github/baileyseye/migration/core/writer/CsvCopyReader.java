package io.github.baileyseye.migration.core.writer;

import io.github.baileyseye.migration.core.model.ColumnPlan;
import io.github.baileyseye.migration.core.model.TablePlan;
import java.io.IOException;
import java.io.InputStream;
import java.io.Reader;
import java.sql.Blob;
import java.sql.Clob;
import java.sql.SQLException;
import java.util.Iterator;
import java.util.List;
import java.util.Map;

/**
 * Streams rows as PostgreSQL {@code COPY ... FORMAT csv} input.
 *
 * <p>Rows are rendered lazily, so a CLOB or BLOB is never copied into a single Java string or byte
 * array. This keeps memory bounded by the internal buffer size instead of the size of the LOBs in a
 * chunk.
 */
final class CsvCopyReader extends Reader {

  private static final int BUFFER_SIZE = 8 * 1024;
  private static final char[] HEX = "0123456789abcdef".toCharArray();

  private final Iterator<Map<String, Object>> rows;
  private final TablePlan plan;
  private final CopyValueFormatter formatter;
  private final StringBuilder pending = new StringBuilder(BUFFER_SIZE);
  private final char[] charBuffer = new char[BUFFER_SIZE];
  private final byte[] byteBuffer = new byte[BUFFER_SIZE];

  private int pendingIndex;
  private Map<String, Object> row;
  private int columnIndex;
  private Reader clobReader;
  private InputStream blobStream;
  private boolean closed;

  CsvCopyReader(TablePlan plan, List<Map<String, Object>> rows, CopyValueFormatter formatter) {
    this.plan = plan;
    this.rows = rows.iterator();
    this.formatter = formatter;
  }

  @Override
  public int read(char[] target, int offset, int length) throws IOException {
    if (closed) {
      throw new IOException("CsvCopyReader is closed");
    }

    if (offset < 0 || length < 0 || offset + length > target.length) {
      throw new IndexOutOfBoundsException();
    }

    if (length == 0) {
      return 0;
    }

    int written = 0;

    while (written < length) {
      if (pendingIndex < pending.length()) {
        int count = Math.min(length - written, pending.length() - pendingIndex);
        pending.getChars(pendingIndex, pendingIndex + count, target, offset + written);
        pendingIndex += count;
        written += count;
        continue;
      }

      pending.setLength(0);
      pendingIndex = 0;

      if (!produce()) {
        break;
      }
    }

    return written == 0 ? -1 : written;
  }

  /**
   * Appends the next fragment of CSV to {@link #pending}. Returns {@code false} when all rows have
   * been rendered.
   */
  private boolean produce() throws IOException {
    while (true) {
      if (clobReader != null) {
        renderClobChunk();

        return true;
      }

      if (blobStream != null) {
        renderBlobChunk();

        return true;
      }

      if (row == null) {
        if (!rows.hasNext()) {
          return false;
        }

        row = rows.next();
        columnIndex = 0;
      }

      if (columnIndex >= plan.columns().size()) {
        pending.append('\n');
        row = null;
        columnIndex = 0;

        return true;
      }

      if (columnIndex > 0) {
        pending.append(',');
      }

      ColumnPlan column = plan.columns().get(columnIndex++);
      Object value = value(row, column.sourceColumn());

      if (value == null) {
        continue;
      }

      if (value instanceof Clob clob) {
        pending.append('"');
        clobReader = openClob(clob);
        continue;
      }

      if (value instanceof Blob blob) {
        pending.append("\"\\x");
        blobStream = openBlob(blob);
        continue;
      }

      pending.append(formatter.format(value, column.targetTypeName()));
    }
  }

  private void renderClobChunk() throws IOException {
    int count = clobReader.read(charBuffer, 0, charBuffer.length);

    if (count < 0) {
      pending.append('"');
      closeQuietly(clobReader);
      clobReader = null;

      return;
    }

    for (int index = 0; index < count; index++) {
      char character = charBuffer[index];

      if (character == '"') {
        pending.append("\"\"");
      } else {
        pending.append(character);
      }
    }
  }

  private void renderBlobChunk() throws IOException {
    int count = blobStream.read(byteBuffer, 0, byteBuffer.length);

    if (count < 0) {
      pending.append('"');
      closeQuietly(blobStream);
      blobStream = null;

      return;
    }

    for (int index = 0; index < count; index++) {
      int value = byteBuffer[index] & 0xFF;
      pending.append(HEX[value >>> 4]).append(HEX[value & 0x0F]);
    }
  }

  private Reader openClob(Clob clob) throws IOException {
    try {
      return clob.getCharacterStream();
    } catch (SQLException exception) {
      throw new IOException("Unable to stream Oracle CLOB value", exception);
    }
  }

  private InputStream openBlob(Blob blob) throws IOException {
    try {
      return blob.getBinaryStream();
    } catch (SQLException exception) {
      throw new IOException("Unable to stream Oracle BLOB value", exception);
    }
  }

  private Object value(Map<String, Object> row, String column) {
    Object direct = row.get(column);

    if (direct != null || row.containsKey(column)) {
      return direct;
    }

    return row.entrySet().stream()
      .filter(entry -> entry.getKey().equalsIgnoreCase(column))
      .map(Map.Entry::getValue)
      .findFirst()
      .orElse(null);
  }

  @Override
  public void close() throws IOException {
    closed = true;

    if (clobReader != null) {
      clobReader.close();
      clobReader = null;
    }

    if (blobStream != null) {
      blobStream.close();
      blobStream = null;
    }
  }

  private void closeQuietly(AutoCloseable closeable) {
    try {
      closeable.close();
    } catch (Exception ignored) {
      // The stream belongs to the source row; there is nothing useful to do on close failure.
    }
  }
}
