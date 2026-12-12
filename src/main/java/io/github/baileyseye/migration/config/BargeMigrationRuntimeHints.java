package io.github.baileyseye.migration.config;

import org.springframework.aot.hint.MemberCategory;
import org.springframework.aot.hint.RuntimeHints;
import org.springframework.aot.hint.RuntimeHintsRegistrar;

/** Native-image hints for optional JDBC drivers that are loaded reflectively. */
public class BargeMigrationRuntimeHints implements RuntimeHintsRegistrar {

  @Override
  public void registerHints(RuntimeHints hints, ClassLoader classLoader) {
    registerIfPresent(hints, classLoader, "org.postgresql.PGConnection");
    registerIfPresent(hints, classLoader, "org.postgresql.copy.CopyManager");
    registerIfPresent(hints, classLoader, "oracle.jdbc.OracleDriver");
    registerIfPresent(hints, classLoader, "org.postgresql.Driver");
  }

  private void registerIfPresent(RuntimeHints hints, ClassLoader classLoader, String className) {
    try {
      Class<?> type = Class.forName(className, false, classLoader);
      hints.reflection().registerType(type, MemberCategory.INVOKE_PUBLIC_METHODS,
        MemberCategory.INVOKE_DECLARED_CONSTRUCTORS);
    } catch (ClassNotFoundException ignored) {
      // Optional dependency is absent; nothing to register.
    }
  }
}
