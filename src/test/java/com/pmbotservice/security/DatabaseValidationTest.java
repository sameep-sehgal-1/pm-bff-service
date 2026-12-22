package com.pmbotservice.security;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

import java.sql.*;
import javax.sql.DataSource;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class DatabaseValidationTest {
  private final DataSource source = mock(DataSource.class);
  private final org.springframework.boot.jdbc.autoconfigure.DataSourceProperties credentials =
      new org.springframework.boot.jdbc.autoconfigure.DataSourceProperties();
  private final DatabaseValidation validation =
      new DatabaseValidation(source, new DatabaseSettings("outseer", "core", 3), credentials);

  DatabaseValidationTest() {
    credentials.setUsername("fixture");
    credentials.setPassword(java.util.UUID.randomUUID().toString());
  }

  @Test
  void unavailable() throws Exception {
    when(source.getConnection()).thenThrow(new SQLException("secret"));
    assertThatThrownBy(validation::afterPropertiesSet)
        .hasMessage("Database connectivity or metadata failure");
  }

  @ParameterizedTest
  @ValueSource(strings = {"schema core", "table core.tenants", "table core.users", "none"})
  void metadataOnly(String missing) throws Exception {
    Connection connection = mock(Connection.class);
    DatabaseMetaData metadata = mock(DatabaseMetaData.class);
    when(source.getConnection()).thenReturn(connection);
    when(connection.isValid(3)).thenReturn(true);
    when(connection.getCatalog()).thenReturn("outseer");
    when(connection.getMetaData()).thenReturn(metadata);
    ResultSet schemas = result(!missing.equals("schema core"));
    when(metadata.getSchemas(null, "core")).thenReturn(schemas);
    for (String table : new String[] {"tenants", "users"}) {
      ResultSet rows = result(!missing.equals("table core." + table));
      when(metadata.getTables(null, "core", table, new String[] {"TABLE"})).thenReturn(rows);
    }
    if (missing.equals("none")) validation.afterPropertiesSet();
    else assertThatThrownBy(validation::afterPropertiesSet).hasMessage("Missing " + missing);
    verify(connection).setReadOnly(true);
    verify(connection, never()).createStatement();
    verify(connection, never()).prepareStatement(anyString());
  }

  private ResultSet result(boolean present) throws SQLException {
    ResultSet rows = mock(ResultSet.class);
    when(rows.next()).thenReturn(present);
    return rows;
  }
}
