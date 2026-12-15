package io.github.baileyseye.migration.core.util;

import java.math.BigDecimal;
import java.util.Map;
import java.util.TreeMap;

/**
 * Produces a canonical JSON representation independent of whitespace, object key order and number
 * formatting. Used to compare Oracle JSON text with PostgreSQL json/jsonb values during checksum
 * validation.
 *
 * @since 1.0.0
 */
public final class JsonCanonicalizer {

  private JsonCanonicalizer() {
  }

  /** Canonicalizes a JSON document. Throws {@link IllegalArgumentException} for invalid input. */
  public static String canonicalize(String json) {
    if (json == null) {
      return null;
    }

    Parser parser = new Parser(json);
    parser.skipWhitespace();
    String value = parser.parseValue();
    parser.skipWhitespace();

    if (!parser.atEnd()) {
      throw parser.error("Unexpected trailing characters");
    }

    return value;
  }

  private static final class Parser {

    private final String input;
    private int index;

    private Parser(String input) {
      this.input = input;
    }

    private String parseValue() {
      skipWhitespace();

      if (atEnd()) {
        throw error("Unexpected end of JSON");
      }

      char current = input.charAt(index);

      return switch (current) {
        case '{' -> parseObject();
        case '[' -> parseArray();
        case '"' -> quote(parseString());
        case 't' -> parseLiteral("true", "true");
        case 'f' -> parseLiteral("false", "false");
        case 'n' -> parseLiteral("null", "null");
        default -> {
          if (current == '-' || isDigit(current)) {
            yield parseNumber();
          }

          throw error("Unexpected character '" + current + "'");
        }
      };
    }

    private String parseObject() {
      expect('{');
      skipWhitespace();
      Map<String, String> entries = new TreeMap<>();

      if (peek('}')) {
        index++;

        return "{}";
      }

      while (true) {
        skipWhitespace();

        if (!peek('"')) {
          throw error("Expected object key");
        }

        String key = parseString();
        skipWhitespace();
        expect(':');
        String value = parseValue();
        entries.put(key, value);
        skipWhitespace();

        if (peek('}')) {
          index++;

          break;
        }

        expect(',');
      }

      StringBuilder result = new StringBuilder("{");
      boolean first = true;

      for (Map.Entry<String, String> entry : entries.entrySet()) {
        if (!first) {
          result.append(',');
        }

        first = false;
        result.append(quote(entry.getKey())).append(':').append(entry.getValue());
      }

      return result.append('}').toString();
    }

    private String parseArray() {
      expect('[');
      skipWhitespace();

      if (peek(']')) {
        index++;

        return "[]";
      }

      StringBuilder result = new StringBuilder("[");
      boolean first = true;

      while (true) {
        if (!first) {
          result.append(',');
        }

        first = false;
        result.append(parseValue());
        skipWhitespace();

        if (peek(']')) {
          index++;

          break;
        }

        expect(',');
      }

      return result.append(']').toString();
    }

    private String parseString() {
      expect('"');
      StringBuilder result = new StringBuilder();

      while (!atEnd()) {
        char current = input.charAt(index++);

        if (current == '"') {
          return result.toString();
        }

        if (current == '\\') {
          if (atEnd()) {
            throw error("Unterminated escape sequence");
          }

          char escape = input.charAt(index++);

          switch (escape) {
            case '"' -> result.append('"');
            case '\\' -> result.append('\\');
            case '/' -> result.append('/');
            case 'b' -> result.append('\b');
            case 'f' -> result.append('\f');
            case 'n' -> result.append('\n');
            case 'r' -> result.append('\r');
            case 't' -> result.append('\t');
            case 'u' -> {
              if (index + 4 > input.length()) {
                throw error("Unterminated unicode escape");
              }

              String hex = input.substring(index, index + 4);
              index += 4;

              try {
                result.append((char) Integer.parseInt(hex, 16));
              } catch (NumberFormatException exception) {
                throw error("Invalid unicode escape");
              }
            }
            default -> throw error("Invalid escape sequence");
          }
        } else {
          if (current < 0x20) {
            throw error("Control character in string");
          }

          result.append(current);
        }
      }

      throw error("Unterminated string");
    }

    private String parseNumber() {
      int start = index;

      if (peek('-')) {
        index++;
      }

      if (atEnd()) {
        throw error("Incomplete number");
      }

      char first = input.charAt(index);

      if (first == '0') {
        index++;
      } else if (first >= '1' && first <= '9') {
        while (!atEnd() && isDigit(input.charAt(index))) {
          index++;
        }
      } else {
        throw error("Invalid number");
      }

      if (peek('.')) {
        index++;

        if (atEnd() || !isDigit(input.charAt(index))) {
          throw error("Invalid fraction");
        }

        while (!atEnd() && isDigit(input.charAt(index))) {
          index++;
        }
      }

      if (peek('e') || peek('E')) {
        index++;

        if (peek('+') || peek('-')) {
          index++;
        }

        if (atEnd() || !isDigit(input.charAt(index))) {
          throw error("Invalid exponent");
        }

        while (!atEnd() && isDigit(input.charAt(index))) {
          index++;
        }
      }

      String token = input.substring(start, index);

      try {
        return new BigDecimal(token).stripTrailingZeros().toPlainString();
      } catch (NumberFormatException exception) {
        throw error("Invalid number");
      }
    }

    private String parseLiteral(String literal, String canonical) {
      if (!input.startsWith(literal, index)) {
        throw error("Invalid literal");
      }

      index += literal.length();

      return canonical;
    }

    private String quote(String value) {
      StringBuilder result = new StringBuilder(value.length() + 2).append('"');

      for (int position = 0; position < value.length(); position++) {
        char current = value.charAt(position);

        switch (current) {
          case '"' -> result.append("\\\"");
          case '\\' -> result.append("\\\\");
          case '\b' -> result.append("\\b");
          case '\f' -> result.append("\\f");
          case '\n' -> result.append("\\n");
          case '\r' -> result.append("\\r");
          case '\t' -> result.append("\\t");
          default -> {
            if (current < 0x20) {
              result.append(String.format("\\u%04x", (int) current));
            } else {
              result.append(current);
            }
          }
        }
      }

      return result.append('"').toString();
    }

    private void skipWhitespace() {
      while (!atEnd()) {
        char current = input.charAt(index);

        if (current == ' ' || current == '\t' || current == '\n' || current == '\r') {
          index++;
        } else {
          return;
        }
      }
    }

    private void expect(char expected) {
      if (atEnd()) {
        throw error("Expected '" + expected + "'");
      }

      char actual = input.charAt(index++);

      if (actual != expected) {
        throw error("Expected '" + expected + "' but found '" + actual + "'");
      }
    }

    private boolean peek(char character) {
      return !atEnd() && input.charAt(index) == character;
    }

    private boolean atEnd() {
      return index >= input.length();
    }

    private static boolean isDigit(char character) {
      return character >= '0' && character <= '9';
    }

    private IllegalArgumentException error(String message) {
      return new IllegalArgumentException(message + " at position " + index);
    }
  }
}
