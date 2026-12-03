import org.springframework.boot.gradle.tasks.bundling.BootJar

plugins {
  `java-library`
  `maven-publish`
  signing
  id("org.springframework.boot") version "4.1.2"
}

group = "io.eyesyes"
version = "0.1.0-SNAPSHOT"
description = "EyesYes Oracle Migration Starter"

java {
  toolchain {
    languageVersion = JavaLanguageVersion.of(17)
  }
  withSourcesJar()
  withJavadocJar()
}

repositories {
  mavenCentral()
}

dependencies {
  api(platform("org.springframework.boot:spring-boot-dependencies:4.1.2"))

  api("org.springframework.boot:spring-boot-autoconfigure")
  api("org.springframework.boot:spring-boot-jdbc")
  api("org.springframework:spring-jdbc")

  annotationProcessor(platform("org.springframework.boot:spring-boot-dependencies:4.1.2"))
  annotationProcessor("org.springframework.boot:spring-boot-configuration-processor")
  compileOnly("org.springframework.boot:spring-boot-configuration-processor")

  // Optional integrations. They are declared as <optional>true</optional> in the published POM.
  compileOnly("org.springframework.boot:spring-boot-starter-web")
  compileOnly("com.oracle.database.jdbc:ojdbc11")
  compileOnly("org.postgresql:postgresql")

  testImplementation("org.springframework.boot:spring-boot-starter-jdbc")
  testImplementation("org.springframework.boot:spring-boot-starter-test")
  testImplementation("org.springframework.boot:spring-boot-starter-webmvc")
  testImplementation("org.assertj:assertj-core")
  testImplementation("org.testcontainers:junit-jupiter:1.21.3")
  testImplementation("org.testcontainers:postgresql:1.21.3")
  testImplementation("org.testcontainers:oracle-xe:1.21.3")
  testRuntimeOnly("com.oracle.database.jdbc:ojdbc11")
  testRuntimeOnly("org.postgresql:postgresql")
  testRuntimeOnly("org.junit.platform:junit-platform-launcher")
}

tasks.named<BootJar>("bootJar") {
  enabled = false
}

tasks.jar {
  archiveClassifier.set("")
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

publishing {
  publications {
    create<MavenPublication>("mavenJava") {
      from(components["java"])

      pom {
        name.set("EyesYes Oracle Migration Starter")
        description.set(
          "Spring Boot starter for one-way Oracle to PostgreSQL data migration: " +
            "metadata discovery, type mapping, chunked reads, COPY writes, validation and job audit."
        )
        url.set("https://github.com/eyesyes/eyesyes-oracle-migration-starter")
        licenses {
          license {
            name.set("Apache License, Version 2.0")
            url.set("https://www.apache.org/licenses/LICENSE-2.0.txt")
            distribution.set("repo")
          }
        }
        developers {
          developer {
            id.set("eyesyes")
            name.set("EyesYes")
            email.set("dev@eyesyes.io")
          }
        }
        scm {
          connection.set("scm:git:git://github.com/eyesyes/eyesyes-oracle-migration-starter.git")
          developerConnection.set("scm:git:ssh://github.com/eyesyes/eyesyes-oracle-migration-starter.git")
          url.set("https://github.com/eyesyes/eyesyes-oracle-migration-starter")
        }
        withXml {
          val root = asNode()
          val existing = root.get("dependencies") as? groovy.util.NodeList
          val dependencies = existing?.firstOrNull() as? groovy.util.Node
            ?: root.appendNode("dependencies")

          fun optional(groupId: String, artifactId: String, version: String) {
            val dependency = dependencies.appendNode("dependency")
            dependency.appendNode("groupId", groupId)
            dependency.appendNode("artifactId", artifactId)
            dependency.appendNode("version", version)
            dependency.appendNode("scope", "provided")
            dependency.appendNode("optional", "true")
          }

          optional("com.oracle.database.jdbc", "ojdbc11", "23.26.3.0.0")
          optional("org.postgresql", "postgresql", "42.7.14")
          optional("org.springframework.boot", "spring-boot-starter-web", "4.1.2")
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
