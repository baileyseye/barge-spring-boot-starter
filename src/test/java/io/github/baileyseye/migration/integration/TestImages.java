package io.github.baileyseye.migration.integration;

/** Container images used by integration tests; override with environment variables for local matrices. */
final class TestImages {

  static final String POSTGRES = environment("BARGE_TEST_POSTGRES_IMAGE", "postgres:17-alpine");
  static final String ORACLE = environment("BARGE_TEST_ORACLE_IMAGE", "gvenzl/oracle-free:23-slim");

  private TestImages() {
  }

  private static String environment(String name, String fallback) {
    String value = System.getenv(name);

    return value == null || value.isBlank() ? fallback : value;
  }
}
