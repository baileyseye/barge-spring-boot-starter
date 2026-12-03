plugins {
  java
  id("org.springframework.boot") version "4.1.2"
}

group = "io.eyesyes.samples"
version = "0.0.1-SNAPSHOT"

java {
  toolchain {
    languageVersion = JavaLanguageVersion.of(17)
  }
}

repositories {
  mavenLocal()
  mavenCentral()
}

dependencies {
  implementation(platform("org.springframework.boot:spring-boot-dependencies:4.1.2"))
  implementation("io.eyesyes:eyesyes-oracle-migration-starter:0.1.0-SNAPSHOT")
  implementation("org.springframework.boot:spring-boot-starter-jdbc")

  // Oracle licensing: the starter never pulls the Oracle driver transitively.
  runtimeOnly("com.oracle.database.jdbc:ojdbc11")
  runtimeOnly("org.postgresql:postgresql")
}
