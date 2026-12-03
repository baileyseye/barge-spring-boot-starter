import org.gradle.api.tasks.bundling.Zip
import org.springframework.boot.gradle.tasks.bundling.BootJar

plugins {
  `java-library`
  checkstyle
  `maven-publish`
  signing
  id("org.springframework.boot") version "3.5.16"
}

group = "io.github.baileyseye"
version = providers.gradleProperty("releaseVersion").orNull ?: "0.1.0-SNAPSHOT"
description = "Barge Spring Boot Starter"

java {
  toolchain {
    languageVersion = JavaLanguageVersion.of(17)
  }
  withSourcesJar()
  withJavadocJar()
}

dependencyLocking {
  lockAllConfigurations()
}

checkstyle {
  configFile = file("config/checkstyle/checkstyle.xml")
  isIgnoreFailures = false
  maxWarnings = 0
}

tasks.withType<Checkstyle>().configureEach {
  reports {
    xml.required.set(true)
    html.required.set(true)
  }
}

repositories {
  mavenCentral()
}

dependencies {
  api(platform("org.springframework.boot:spring-boot-dependencies:3.5.16"))

  api("org.springframework.boot:spring-boot-autoconfigure")
  api("org.springframework:spring-jdbc")
  api("org.slf4j:slf4j-api")

  annotationProcessor(platform("org.springframework.boot:spring-boot-dependencies:3.5.16"))
  annotationProcessor("org.springframework.boot:spring-boot-configuration-processor")
  compileOnly("org.springframework.boot:spring-boot-configuration-processor")

  // Optional integrations. They are declared as <optional>true</optional> in the published POM.
  compileOnly("org.springframework.boot:spring-boot-actuator")
  compileOnly("io.micrometer:micrometer-core")
  compileOnly("com.oracle.database.jdbc:ojdbc11")
  compileOnly("org.postgresql:postgresql")

  testImplementation("org.springframework.boot:spring-boot-starter-jdbc")
  testImplementation("org.springframework.boot:spring-boot-starter-test")
  testImplementation("org.springframework.boot:spring-boot-actuator")
  testImplementation("io.micrometer:micrometer-core")
  testImplementation("org.assertj:assertj-core")
  testImplementation("org.testcontainers:junit-jupiter:1.21.3")
  testImplementation("org.testcontainers:postgresql:1.21.3")
  testImplementation("org.testcontainers:oracle-xe:1.21.4")
  testRuntimeOnly("com.oracle.database.jdbc:ojdbc11")
  testRuntimeOnly("org.postgresql:postgresql")
  testRuntimeOnly("org.junit.platform:junit-platform-launcher")
}

tasks.named<BootJar>("bootJar") {
  enabled = false
}

tasks.jar {
  archiveClassifier.set("")
  manifest {
    attributes("Automatic-Module-Name" to "io.github.baileyseye.migration")
  }
}

tasks.withType<Javadoc>().configureEach {
  (options as StandardJavadocDocletOptions).apply {
    addStringOption("Xdoclint:none", "-quiet")
    encoding = "UTF-8"
  }
}

tasks.withType<JavaCompile>().configureEach {
  options.encoding = "UTF-8"
  options.compilerArgs.add("-parameters")
}

val integrationTest = tasks.register<Test>("integrationTest") {
  description = "Runs Testcontainers based integration tests."
  group = LifecycleBasePlugin.VERIFICATION_GROUP
  testClassesDirs = sourceSets.test.get().output.classesDirs
  classpath = sourceSets.test.get().runtimeClasspath
  useJUnitPlatform {
    includeTags("integration")
  }
  shouldRunAfter(tasks.test)
}

tasks.test {
  useJUnitPlatform {
    excludeTags("integration")
  }
}

tasks.check {
  dependsOn(integrationTest)
}

val bundleRelease = tasks.register<Zip>("bundleRelease") {
  group = "publishing"
  description = "Builds a signed Maven Central bundle zip from the local staging repository."
  dependsOn("publish")
  from(layout.buildDirectory.dir("staging-repo")) {
    exclude("**/maven-metadata.xml*")
  }
  archiveFileName.set("barge-spring-boot-starter-${project.version}.zip")
  destinationDirectory.set(layout.buildDirectory.dir("central-bundle"))
}

publishing {
  publications {
    create<MavenPublication>("mavenJava") {
      from(components["java"])

      pom {
        name.set("Barge Spring Boot Starter")
        description.set(
          "Spring Boot starter for one-way Oracle to PostgreSQL data migration: " +
            "metadata discovery, type mapping, chunked reads, COPY writes, validation and job audit."
        )
        url.set("https://github.com/baileyseye/barge-spring-boot-starter")
        licenses {
          license {
            name.set("Apache License, Version 2.0")
            url.set("https://www.apache.org/licenses/LICENSE-2.0.txt")
            distribution.set("repo")
          }
        }
        developers {
          developer {
            id.set("baileyseye")
            name.set("baileyseye")
            email.set("baileyseye@users.noreply.github.com")
          }
        }
        scm {
          connection.set("scm:git:git://github.com/baileyseye/barge-spring-boot-starter.git")
          developerConnection.set("scm:git:ssh://github.com/baileyseye/barge-spring-boot-starter.git")
          url.set("https://github.com/baileyseye/barge-spring-boot-starter")
        }
        withXml {
          val root = asNode()
          val existing = root.get("dependencies") as? groovy.util.NodeList
          val dependencies = existing?.firstOrNull() as? groovy.util.Node
            ?: root.appendNode("dependencies")

          // Versions are managed by the imported Spring Boot BOM above. Keeping them out of
          // optional dependencies avoids publishing stale driver versions.
          fun optional(groupId: String, artifactId: String) {
            val dependency = dependencies.appendNode("dependency")
            dependency.appendNode("groupId", groupId)
            dependency.appendNode("artifactId", artifactId)
            dependency.appendNode("scope", "provided")
            dependency.appendNode("optional", "true")
          }

          optional("com.oracle.database.jdbc", "ojdbc11")
          optional("org.postgresql", "postgresql")
          optional("org.springframework.boot", "spring-boot-actuator")
          optional("io.micrometer", "micrometer-core")
        }
      }
    }
  }

  repositories {
    // Maven Central Portal consumes a signed bundle. Publish to a local staging directory
    // and upload the resulting ZIP through the Portal UI or the publisher CLI/plugin.
    maven {
      name = "localStaging"
      url = uri(layout.buildDirectory.dir("staging-repo"))
    }
  }
}

signing {
  val signingKey = findProperty("signingKey") as String?
  val signingPassword = findProperty("signingPassword") as String?

  if (signingKey != null && signingPassword != null) {
    useInMemoryPgpKeys(signingKey, signingPassword)
    sign(publishing.publications)
  }
}
