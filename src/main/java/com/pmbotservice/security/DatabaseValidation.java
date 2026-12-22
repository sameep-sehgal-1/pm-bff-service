package com.pmbotservice.security;

import java.sql.*;
import javax.sql.DataSource;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.InitializingBean;
import org.springframework.boot.jdbc.autoconfigure.DataSourceProperties;
import org.springframework.stereotype.Component;

@Component
@RequiredArgsConstructor
@Slf4j
class DatabaseValidation implements InitializingBean {
  private final DataSource source;
  private final DatabaseSettings settings;
  private final DataSourceProperties credentials;

  @Override
  public void afterPropertiesSet() {
    if (!org.springframework.util.StringUtils.hasText(credentials.getUsername())
        || !org.springframework.util.StringUtils.hasText(credentials.getPassword())) {
      throw new IllegalStateException("Database username and password are required");
    }
    try (Connection connection = source.getConnection()) {
      connection.setReadOnly(true);
      if (!connection.isValid(settings.validationTimeoutSeconds())) throw new SQLException();
      if (!settings.name().equalsIgnoreCase(connection.getCatalog())) {
        throw new IllegalStateException("Unexpected database, expected " + settings.name());
      }
      String schema = settings.schema();
      DatabaseMetaData metadata = connection.getMetaData();
      try (ResultSet schemas = metadata.getSchemas(null, schema)) {
        if (!schemas.next()) throw new IllegalStateException("Missing schema " + schema);
      }
      for (String table : new String[] {"tenants", "users"}) {
        try (ResultSet tables = metadata.getTables(null, schema, table, new String[] {"TABLE"})) {
          if (!tables.next())
            throw new IllegalStateException("Missing table " + schema + "." + table);
        }
      }
      log.info("Validated database={} schema={} tables=tenants,users", settings.name(), schema);
    } catch (SQLException failure) {
      log.error("Database connectivity or metadata failure SQLState={}", failure.getSQLState());
      throw new IllegalStateException("Database connectivity or metadata failure");
    } catch (IllegalStateException failure) {
      log.error("Database validation failed {}", failure.getMessage());
      throw failure;
    }
  }
}
