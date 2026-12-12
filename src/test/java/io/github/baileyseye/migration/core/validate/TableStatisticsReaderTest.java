package io.github.baileyseye.migration.core.validate;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import io.github.baileyseye.migration.config.BargeMigrationProperties;
import io.github.baileyseye.migration.core.metadata.MetadataProvider;
import io.github.baileyseye.migration.core.model.ColumnMetadata;
import io.github.baileyseye.migration.core.model.ColumnPlan;
import io.github.baileyseye.migration.core.model.TablePlan;
import io.github.baileyseye.migration.core.writer.TargetWriter;
import java.sql.Types;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.jdbc.core.JdbcTemplate;

class TableStatisticsReaderTest {

  private final JdbcTemplate source = mock(JdbcTemplate.class);
  private final JdbcTemplate target = mock(JdbcTemplate.class);
  private final MetadataProvider metadataProvider = mock(MetadataProvider.class);
  private final TargetWriter targetWriter = mock(TargetWriter.class);
  private final BargeMigrationProperties properties = new BargeMigrationProperties();
  private final TableStatisticsReader reader = new TableStatisticsReader(
    source, target, metadataProvider, targetWriter, properties);

  @Test
  void doesNotEmitABooleanCaseForABitTarget() {
    TablePlan plan = new TablePlan("src", "tgt",
      List.of(new ColumnPlan("ID", "id", "bit")), null, null);
    when(metadataProvider.listColumns("src")).thenReturn(List.of(
      new ColumnMetadata("ID", "NUMBER", Types.NUMERIC, 10, 0, false, null, false)));
    when(targetWriter.listColumns("tgt")).thenReturn(List.of(
      new ColumnMetadata("id", "bit", Types.BIT, 1, 0, false, null, false)));
    when(source.queryForMap(anyString())).thenReturn(Map.of("row_count", 0L, "nn_0", 0L));
    when(target.queryForMap(anyString())).thenReturn(Map.of("row_count", 0L, "nn_0", 0L));

    reader.read(plan);

    ArgumentCaptor<String> sql = ArgumentCaptor.forClass(String.class);
    verify(target).queryForMap(sql.capture());
    assertThat(sql.getValue()).doesNotContain("CASE WHEN");
  }
}
