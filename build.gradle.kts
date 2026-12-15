import org.gradle.api.tasks.bundling.Zip
import org.springframework.boot.gradle.tasks.bundling.BootJar

plugins {
  `java-library`
  checkstyle
  `maven-publish`
  signing
  id("org.springframework.boot") version "4.2.0"
}

group = "io.github.baileyseye"
version = providers.gradleProperty("releaseVersion").orNull
  ?: providers.gradleProperty("version").getOrElse("0.5.0")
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
  // The Spring Boot BOM is used for this build only. A published starter must not export it:
  // importing it would constrain the consumer's entire Spring Boot dependency graph.
  annotationProcessor(platform(libs.spring.boot.bom))
  compileOnly(platform(libs.spring.boot.bom))
  testImplementation(platform(libs.spring.boot.bom))

  // Published API dependencies carry explicit versions, like Spring Boot's own starter POMs.
  api(libs.spring.boot.autoconfigure)
  api(libs.spring.boot.jdbc)
  api(libs.spring.jdbc)
  api(libs.slf4j.api)

  annotationProcessor("org.springframework.boot:spring-boot-configuration-processor")
  compileOnly("org.springframework.boot:spring-boot-configuration-processor")

  // Optional integrations. They are declared as <optional>true</optional> in the published POM.
  compileOnly(libs.spring.boot.health)
  compileOnly(libs.micrometer.core)
  compileOnly(libs.ojdbc11)
  compileOnly(libs.postgresql)

  testImplementation("org.springframework.boot:spring-boot-starter-jdbc")
  testImplementation("org.springframework.boot:spring-boot-starter-test")
  testImplementation(libs.spring.boot.health)
  testImplementation(libs.micrometer.core)
  testImplementation("org.assertj:assertj-core")
  testImplementation("org.testcontainers:testcontainers-junit-jupiter:2.0.5")
  testImplementation("org.testcontainers:testcontainers-postgresql:2.0.5")
  testImplementation("org.testcontainers:testcontainers-oracle-free:2.0.5")
  testRuntimeOnly(libs.ojdbc11)
  testRuntimeOnly(libs.postgresql)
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
  systemProperty(
    "updateApiBaseline",
    providers.gradleProperty("updateApiBaseline").orNull ?: "false",
  )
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

          // Optional integrations are not part of the runtime contract, but Maven Central still
          // requires a version for every dependency, including optional ones.
          fun optional(groupId: String, artifactId: String, version: String) {
            val dependency = dependencies.appendNode("dependency")
            dependency.appendNode("groupId", groupId)
            dependency.appendNode("artifactId", artifactId)
            dependency.appendNode("version", version)
            dependency.appendNode("scope", "provided")
            dependency.appendNode("optional", "true")
          }

          optional("com.oracle.database.jdbc", "ojdbc11", libs.versions.oracle.jdbc.get())
          optional("org.postgresql", "postgresql", libs.versions.postgresql.get())
          optional("org.springframework.boot", "spring-boot-health", libs.versions.spring.boot.get())
          optional("io.micrometer", "micrometer-core", libs.versions.micrometer.get())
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

val verifyPublishedMetadata = tasks.register("verifyPublishedMetadata") {
  group = LifecycleBasePlugin.VERIFICATION_GROUP
  description = "Fails if the published POM or Gradle metadata exports the Spring Boot BOM."
  dependsOn(
    "generatePomFileForMavenJavaPublication",
    "generateMetadataFileForMavenJavaPublication",
  )

  val pomFile = layout.buildDirectory.file("publications/mavenJava/pom-default.xml")
  val moduleFile = layout.buildDirectory.file("publications/mavenJava/module.json")
  inputs.files(pomFile, moduleFile)

  doLast {
    val pom = pomFile.get().asFile.readText()
    check(!pom.contains("<dependencyManagement>")) {
      "The published POM must not import spring-boot-dependencies; use explicit versions instead."
    }
    listOf(
      "spring-boot-autoconfigure",
      "spring-boot-jdbc",
      "spring-jdbc",
      "slf4j-api",
      "ojdbc11",
      "postgresql",
      "spring-boot-health",
      "micrometer-core",
    ).forEach { artifact ->
      check(Regex("<artifactId>$artifact</artifactId>\\s*<version>[^<]+</version>").containsMatchIn(pom)) {
        "$artifact must have an explicit version in the published POM."
      }
    }
    listOf("ojdbc11", "postgresql", "spring-boot-health", "micrometer-core").forEach { artifact ->
      val dependency = Regex(
        "<dependency>\\s*<groupId>[^<]+</groupId>\\s*<artifactId>$artifact</artifactId>.*?</dependency>",
        RegexOption.DOT_MATCHES_ALL,
      ).find(pom)?.value
      check(dependency != null && dependency.contains("<optional>true</optional>")
        && dependency.contains("<scope>provided</scope>")) {
        "$artifact must stay optional/provided in the published POM."
      }
    }

    val module = moduleFile.get().asFile.readText()
    check(!Regex("\"org.gradle.category\"\\s*:\\s*\"platform\"").containsMatchIn(module)) {
      "The published Gradle metadata must not export a platform dependency."
    }
  }
}

tasks.check {
  dependsOn(verifyPublishedMetadata)
}
