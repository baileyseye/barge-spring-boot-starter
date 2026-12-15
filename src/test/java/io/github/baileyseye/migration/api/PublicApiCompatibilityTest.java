package io.github.baileyseye.migration.api;

import static org.assertj.core.api.Assertions.assertThat;

import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.lang.reflect.Type;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;

/**
 * Guards the frozen 1.x public API against accidental signature changes. Regenerate the baseline
 * intentionally with {@code ./gradlew test -PupdateApiBaseline=true --tests ...}.
 */
class PublicApiCompatibilityTest {

  private static final String PACKAGE_PATH = "io/github/baileyseye/migration";
  private static final Path BASELINE = Paths.get("src/test/resources/api/public-api-baseline.txt");

  @Test
  void publicApiMatchesTheCommittedBaseline() throws Exception {
    String actual = describePublicApi();

    if (Boolean.getBoolean("updateApiBaseline")) {
      Files.createDirectories(BASELINE.getParent());
      Files.writeString(BASELINE, actual, StandardCharsets.UTF_8);
    }

    assertThat(Files.exists(BASELINE))
      .as("API baseline %s is missing; run with -PupdateApiBaseline=true", BASELINE)
      .isTrue();

    String expected = Files.readString(BASELINE, StandardCharsets.UTF_8);

    assertThat(actual)
      .as("Public API changed. If the change is intentional for a 1.x feature, update "
        + "docs/public-api.md and regenerate src/test/resources/api/public-api-baseline.txt")
      .isEqualTo(expected);
  }

  private String describePublicApi() throws Exception {
    List<String> lines = new ArrayList<>();
    Path root = classesRoot();

    try (Stream<Path> paths = Files.walk(root)) {
      paths.filter(path -> path.toString().endsWith(".class"))
        .sorted(Comparator.comparing(path -> path.toString().replace('\\', '/')))
        .forEach(path -> appendClass(root, path, lines));
    }

    assertThat(lines).as("public API classes were found under %s", root).isNotEmpty();
    lines.sort(String::compareTo);

    return String.join("\n", lines) + "\n";
  }

  private Path classesRoot() throws Exception {
    URL codesource = io.github.baileyseye.migration.job.MigrationRunner.class
      .getProtectionDomain().getCodeSource().getLocation();
    Path root = Paths.get(codesource.toURI()).resolve(PACKAGE_PATH);

    if (!Files.isDirectory(root)) {
      throw new IllegalStateException("Main classes are not available at " + root);
    }

    return root;
  }

  private void appendClass(Path root, Path file, List<String> lines) {
    String relative = root.relativize(file).toString().replace('\\', '/');
    String className = "io.github.baileyseye.migration."
      + relative.substring(0, relative.length() - ".class".length()).replace('/', '.');

    Class<?> type;

    try {
      type = Class.forName(className, false, getClass().getClassLoader());
    } catch (ClassNotFoundException | LinkageError exception) {
      throw new IllegalStateException("Unable to inspect public API class " + className, exception);
    }

    if (!Modifier.isPublic(type.getModifiers())) {
      return;
    }

    StringBuilder header = new StringBuilder("TYPE ")
      .append(type.getName())
      .append(' ')
      .append(type.isInterface() ? "interface" : type.isEnum() ? "enum" : type.isRecord() ? "record"
        : "class")
      .append(' ')
      .append(Modifier.toString(type.getModifiers()));

    if (!type.isInterface() && type.getSuperclass() != null) {
      header.append(" extends ").append(type.getSuperclass().getTypeName());
    }

    Type[] interfaces = type.getGenericInterfaces();

    if (interfaces.length > 0) {
      header.append(" implements ");

      for (int index = 0; index < interfaces.length; index++) {
        if (index > 0) {
          header.append(", ");
        }

        header.append(interfaces[index].getTypeName());
      }
    }

    lines.add(header.toString());

    for (Field field : type.getDeclaredFields()) {
      int modifiers = field.getModifiers();

      if (Modifier.isPublic(modifiers) || Modifier.isProtected(modifiers)) {
        lines.add("  FIELD " + Modifier.toString(modifiers) + " " + field.getGenericType().getTypeName()
          + " " + field.getName());
      }
    }

    for (Constructor<?> constructor : type.getDeclaredConstructors()) {
      int modifiers = constructor.getModifiers();

      if ((Modifier.isPublic(modifiers) || Modifier.isProtected(modifiers))
        && !constructor.isSynthetic()) {
        lines.add("  CTOR " + Modifier.toString(modifiers) + " " + type.getName()
          + parameters(constructor.getGenericParameterTypes())
          + throwsClause(constructor.getGenericExceptionTypes()));
      }
    }

    for (Method method : type.getDeclaredMethods()) {
      int modifiers = method.getModifiers();

      if ((Modifier.isPublic(modifiers) || Modifier.isProtected(modifiers))
        && !method.isSynthetic() && !method.isBridge()) {
        lines.add("  METHOD " + Modifier.toString(modifiers) + " " + type.getSimpleName() + "."
          + method.getName() + parameters(method.getGenericParameterTypes()) + " returns "
          + method.getGenericReturnType().getTypeName() + throwsClause(method.getGenericExceptionTypes()));
      }
    }
  }

  private String parameters(Type[] types) {
    StringBuilder builder = new StringBuilder("(");

    for (int index = 0; index < types.length; index++) {
      if (index > 0) {
        builder.append(", ");
      }

      builder.append(types[index].getTypeName());
    }

    return builder.append(')').toString();
  }

  private String throwsClause(Type[] types) {
    if (types.length == 0) {
      return "";
    }

    return " throws " + Arrays.stream(types)
      .map(Type::getTypeName)
      .sorted()
      .reduce((left, right) -> left + ", " + right)
      .orElse("");
  }
}
