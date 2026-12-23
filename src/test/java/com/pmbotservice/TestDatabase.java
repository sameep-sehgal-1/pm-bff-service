package com.pmbotservice;

import java.security.SecureRandom;
import java.sql.DriverManager;
import java.util.*;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

public abstract class TestDatabase {
  private static final String PASSWORD = UUID.randomUUID().toString();
  protected static final String TENANT = "a38e0adb-a032-44ee-940a-c6df54c9efae";

  @DynamicPropertySource
  static void configure(DynamicPropertyRegistry properties) throws Exception {
    String url = System.getenv("TEST_OUTSEER_URL");
    if (url == null) {
      url = "jdbc:h2:mem:outseer;MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1";
      // Independent test fixture, provisioned before Spring initializes.
      try (var connection = DriverManager.getConnection(url, "sa", PASSWORD);
          var sql = connection.createStatement()) {
        sql.execute("CREATE SCHEMA IF NOT EXISTS core");
        sql.execute(
            """
            CREATE TABLE IF NOT EXISTS core.tenants (tenant_id uuid primary key,
              tenant_name varchar, tenant_code varchar unique, status varchar, created_at timestamp with time zone)
            """);
        sql.execute(
            """
            CREATE TABLE IF NOT EXISTS core.users (user_id uuid primary key,
              tenant_id uuid references core.tenants, username varchar, first_name varchar not null,
              middle_name varchar, last_name varchar not null, email varchar not null, password_hash varchar,
              status varchar, created_at timestamp with time zone, updated_at timestamp with time zone,
              unique(tenant_id,username),unique(tenant_id,email))
            """);
        sql.execute(
            "INSERT INTO core.tenants VALUES ('"
                + TENANT
                + "','Test bank','TEST','ACTIVE',now()) ON CONFLICT DO NOTHING");
      }
      properties.add("spring.datasource.driver-class-name", () -> "org.h2.Driver");
      properties.add("spring.datasource.username", () -> "sa");
      properties.add("spring.datasource.password", () -> PASSWORD);
    }
    String jdbc = url;
    byte[] random = new byte[32];
    new SecureRandom().nextBytes(random);
    properties.add("spring.datasource.url", () -> jdbc);
    properties.add("auth.key", () -> Base64.getEncoder().encodeToString(random));
    properties.add("auth.bcrypt-cost", () -> 10);
    properties.add("ml-agent.mode", () -> "mock");
    properties.add("chatbot.cors.allowed-origins", () -> "https://test.example");
  }
}
