package io.github.baileyseye.migration.core.type;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.baileyseye.migration.core.model.ColumnMetadata;
import java.sql.Types;
import org.junit.jupiter.api.Test;

class OracleToPostgresTypeMapperTest {

  private final OracleToPostgresTypeMapper mapper = new OracleToPostgresTypeMapper();

  @Test
  void mapsNumbersByPrecisionAndScale() {
    assertThat(mapper.map("NUMBER", Types.NUMERIC, 3, 0)).isEqualTo("smallint");
    assertThat(mapper.map("NUMBER", Types.NUMERIC, 9, 0)).isEqualTo("integer");
    assertThat(mapper.map("NUMBER", Types.NUMERIC, 15, 0)).isEqualTo("bigint");
    assertThat(mapper.map("NUMBER", Types.NUMERIC, 20, 0)).isEqualTo("numeric(20)");
    assertThat(mapper.map("NUMBER", Types.NUMERIC, 12, 2)).isEqualTo("numeric(12,2)");
    assertThat(mapper.map("NUMBER", Types.NUMERIC, 4, -2)).isEqualTo("numeric(4,-2)");
    assertThat(mapper.map("NUMBER", Types.NUMERIC, 0, 0)).isEqualTo("numeric");
    assertThat(mapper.map("NUMBER", Types.NUMERIC, 0, -127)).isEqualTo("numeric");
    assertThat(mapper.map("NUMBER", Types.NUMERIC, 38, -127)).isEqualTo("numeric");
  }

  @Test
  void mapsCharacterTypes() {
    assertThat(mapper.map("VARCHAR2", Types.VARCHAR, 100, 0)).isEqualTo("varchar(100)");
    assertThat(mapper.map("NVARCHAR2", Types.NVARCHAR, 50, 0)).isEqualTo("varchar(50)");
    assertThat(mapper.map("CHAR", Types.CHAR, 10, 0)).isEqualTo("char(10)");
    assertThat(mapper.map("CLOB", Types.CLOB, 0, 0)).isEqualTo("text");
    assertThat(mapper.map("VARCHAR2", Types.VARCHAR, 0, 0)).isEqualTo("text");
  }

  @Test
  void mapsBinaryAndDateTypes() {
    assertThat(mapper.map("BLOB", Types.BLOB, 0, 0)).isEqualTo("bytea");
    assertThat(mapper.map("RAW", Types.VARBINARY, 16, 0)).isEqualTo("bytea");
    assertThat(mapper.map("DATE", Types.TIMESTAMP, 0, 0)).isEqualTo("timestamp");
    assertThat(mapper.map("DATE", Types.DATE, 0, 0)).isEqualTo("timestamp");
    assertThat(mapper.map("TIMESTAMP", Types.TIMESTAMP, 0, 0)).isEqualTo("timestamp");
    assertThat(mapper.map("TIMESTAMP WITH TIME ZONE", Types.TIMESTAMP_WITH_TIMEZONE, 0, 0))
      .isEqualTo("timestamptz");
    assertThat(mapper.map("TIMESTAMP WITH LOCAL TIME ZONE", Types.TIMESTAMP, 0, 0))
      .isEqualTo("timestamp");
  }

  @Test
  void mapsSpecialTypes() {
    assertThat(mapper.map("BOOLEAN", Types.BOOLEAN, 0, 0)).isEqualTo("boolean");
    assertThat(mapper.map("XMLTYPE", Types.SQLXML, 0, 0)).isEqualTo("xml");
    assertThat(mapper.map("ROWID", Types.ROWID, 0, 0)).isEqualTo("varchar(18)");
    assertThat(mapper.map("BINARY_FLOAT", Types.FLOAT, 0, 0)).isEqualTo("real");
    assertThat(mapper.map("BINARY_DOUBLE", Types.DOUBLE, 0, 0)).isEqualTo("double precision");
    assertThat(mapper.map("FLOAT", Types.FLOAT, 0, 0)).isEqualTo("numeric");
    assertThat(mapper.map("FLOAT", Types.FLOAT, 126, 0)).isEqualTo("numeric");
    assertThat(mapper.map("REAL", Types.REAL, 0, 0)).isEqualTo("numeric");
  }

  @Test
  void mapsMetadataRecord() {
    ColumnMetadata column = new ColumnMetadata(
      "AMOUNT", "NUMBER", Types.NUMERIC, 12, 2, true, null, false);

    assertThat(mapper.map(column)).isEqualTo("numeric(12,2)");
  }
}
