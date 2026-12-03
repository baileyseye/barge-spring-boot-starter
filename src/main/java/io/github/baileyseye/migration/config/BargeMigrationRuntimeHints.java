package io.github.baileyseye.migration.config;

import org.springframework.aot.hint.MemberCategory;
import org.springframework.aot.hint.RuntimeHints;
import org.springframework.aot.hint.RuntimeHintsRegistrar;

/** Native-image hints for optional JDBC drivers that are loaded reflectively. */
public class BargeMigrationRuntimeHints implements RuntimeHintsRegistrar {

  @Override
  public void registerHints(RuntimeHints hints, ClassLoader classLoader) {
    registerIfPresent(hints, "org.postgresql.PGConnection");
    registerIfPresent(hints, "org.postgresql.copy.CopyManager");
    registerIfPresent(hints, "oracle.jdbc.OracleDriver");
    registerIfPresent(hints, "org.postgresql.Driver");
  }

  private void registerIfPresent(RuntimeHints hints, String className) {
    try {
      Class<?> type = Class.forName(className, false, getClass().getClassLoader());
      hints.reflection().registerType(type, MemberCategory.INVOKE_PUBLIC_METHODS,
        MemberCategory.INVOKE_DECLARED_CONSTRUCTORS);
    } catch (ClassNotFoundException ignored) {
      // Optional dependency is absent; nothing to register.
    }
  }
}
