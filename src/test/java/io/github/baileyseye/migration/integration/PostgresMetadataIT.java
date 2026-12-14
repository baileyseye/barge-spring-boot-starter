package io.github.baileyseye.migration.integration;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.baileyseye.migration.config.BargeMigrationProperties;
import io.github.baileyseye.migration.core.model.ColumnMetadata;
import io.github.baileyseye.migration.core.writer.CopyValueFormatter;
import io.github.baileyseye.migration.core.writer.PostgresTargetWriter;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

@Tag("integration")
@Testcontainers(disabledWithoutDocker = true)
class PostgresMetadataIT {

  @Container
  static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("postgres:17-alpine");

  @Test
  void discoversPartitionedParentsAndFiltersColumnPatterns() {
    DriverManagerDataSource dataSource = new DriverManagerDataSource(
      POSTGRES.getJdbcUrl(), POSTGRES.getUsername(), POSTGRES.getPassword());
    JdbcTemplate jdbcTemplate = new JdbcTemplate(dataSource);
    jdbcTemplate.execute("CREATE TABLE a_b (id bigint, only_ab text)");
    jdbcTemplate.execute("CREATE TABLE axb (id bigint, only_axb text)");
    jdbcTemplate.execute("CREATE TABLE plain (id bigint)");
    jdbcTemplate.execute("CREATE TABLE gen_target (id bigint,"
      + " doubled bigint GENERATED ALWAYS AS (id * 2) STORED)");
    jdbcTemplate.execute("CREATE TABLE pt (id bigint) PARTITION BY RANGE (id)");
    jdbcTemplate.execute("CREATE TABLE pt_2025 PARTITION OF pt FOR VALUES FROM (0) TO (100)");
    BargeMigrationProperties properties = new BargeMigrationProperties();
    properties.getTarget().setSchema("public");
    PostgresTargetWriter writer = new PostgresTargetWriter(
      dataSource, jdbcTemplate, properties, new CopyValueFormatter());

    assertThat(writer.listTables()).contains("plain", "gen_target", "pt").doesNotContain("pt_2025");
    assertThat(writer.listColumns("a_b")).extracting(ColumnMetadata::name)
      .containsExactlyInAnyOrder("id", "only_ab");
    assertThat(writer.listColumns("gen_target")).extracting(ColumnMetadata::name)
      .containsExactly("id", "doubled");
    assertThat(writer.listColumns("gen_target")).extracting(ColumnMetadata::generated)
      .containsExactly(false, true);
  }
}
