package io.github.baileyseye.migration.core.util;

import java.lang.reflect.Method;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Caches reflective method lookups for optional JDBC driver classes.
 *
 * <p>The Oracle and PostgreSQL drivers stay optional, so their {@code oracle.sql.*} and COPY types
 * are accessed reflectively. Looking up the same {@link Method} for every migrated value or chunk is
 * unnecessary; this cache keeps the lookup cost out of the row hot path.
 */
public final class ReflectionMethods {

  private static final Map<Key, Method> METHODS = new ConcurrentHashMap<>();

  private ReflectionMethods() {
  }

  /**
   * Returns the public method or {@code null} when it does not exist.
   */
  public static Method find(Class<?> type, String name, Class<?>... parameterTypes) {
    Key key = new Key(type, name, List.of(parameterTypes));
    Method cached = METHODS.get(key);

    if (cached != null) {
      return cached;
    }

    try {
      Method method = type.getMethod(name, parameterTypes);
      METHODS.putIfAbsent(key, method);

      return method;
    } catch (NoSuchMethodException exception) {
      return null;
    }
  }

  private record Key(Class<?> type, String name, List<Class<?>> parameterTypes) {
  }
}
