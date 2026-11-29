package com.theok.kra.app.database;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import com.theok.kra.app.testsupport.infrastructure.PostgresFixture;
import com.theok.kra.app.testsupport.infrastructure.PostgresFixture.BootstrapPasswords;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import org.junit.jupiter.api.Test;
import org.testcontainers.DockerClientFactory;
import org.testcontainers.postgresql.PostgreSQLContainer;

class PostgresBootstrapIntegrationTest {
  @Test
  void bootstrapRerunPreservesAppendOnlyAndInfrastructurePrivileges() throws Exception {
    assumeDocker();
    try (var postgres = new PostgreSQLContainer("postgres:18.6")) {
      postgres.start();
      PostgresFixture.bootstrap(postgres);
      PostgresFixture.migrate(postgres);
      PostgresFixture.bootstrap(postgres);
      try (var connection =
              connect(postgres, PostgresFixture.APP_USER, PostgresFixture.APP_PASSWORD, "kra");
          var statement = connection.createStatement()) {
        assertThrows(
            SQLException.class,
            () ->
                statement.executeUpdate(
                    "UPDATE kra.payment_lifecycle_event SET reason = 'tampered'"));
        assertThrows(
            SQLException.class,
            () -> statement.executeUpdate("DELETE FROM kra.payment_lifecycle_event"));
        for (var table :
            new String[] {
              "kra.databasechangelog", "kra.databasechangeloglock", "kra.debezium_offset_storage"
            }) {
          assertThrows(
              SQLException.class,
              () -> statement.executeUpdate("DELETE FROM " + table + " WHERE FALSE"));
        }
      }
    }
  }

  @Test
  void psqlBootstrapCreatesLeastPrivilegedRolesAndPreservesPasswords() throws Exception {
    assumeDocker();
    try (var postgres = new PostgreSQLContainer("postgres:18.6")) {
      postgres.start();
      PostgresFixture.bootstrap(
          postgres,
          new BootstrapPasswords(
              "migrator-first", "app-first", "cdc-first", "cdc-state-first", "temporal-first"));
      PostgresFixture.bootstrap(
          postgres,
          new BootstrapPasswords(
              "migrator-second",
              "app-second",
              "cdc-second",
              "cdc-state-second",
              "temporal-second"));

      try (var connection =
              connect(postgres, postgres.getUsername(), postgres.getPassword(), "kra");
          var statement = connection.createStatement()) {
        statement.execute("SET ROLE kra_migrator");
        statement.execute("CREATE TABLE kra.bootstrap_privilege_probe (id integer primary key)");
      }
      try (var connection = connect(postgres, "kra_app", "app-first", "kra");
          var statement = connection.createStatement()) {
        assertEquals(
            1, statement.executeUpdate("INSERT INTO kra.bootstrap_privilege_probe VALUES (1)"));
      }
      try (var connection = connect(postgres, "kra_cdc", "cdc-first", "kra");
          var statement = connection.createStatement()) {
        try (var rows = statement.executeQuery("SELECT id FROM kra.bootstrap_privilege_probe")) {
          assertTrue(rows.next());
          assertEquals(1, rows.getInt(1));
        }
        assertThrows(
            SQLException.class,
            () -> statement.executeUpdate("INSERT INTO kra.bootstrap_privilege_probe VALUES (2)"));
        assertThrows(
            SQLException.class,
            () -> statement.execute("CREATE TABLE kra.cdc_write_probe (id integer primary key)"));
      }
      try (var connection = connect(postgres, "kra_cdc_state", "cdc-state-first", "kra");
          var statement = connection.createStatement()) {
        assertThrows(
            SQLException.class,
            () -> statement.executeQuery("SELECT id FROM kra.bootstrap_privilege_probe"));
        assertThrows(
            SQLException.class,
            () -> statement.executeUpdate("INSERT INTO kra.bootstrap_privilege_probe VALUES (3)"));
        assertThrows(
            SQLException.class,
            () ->
                statement.execute(
                    "CREATE TABLE kra.cdc_state_write_probe (id integer primary key)"));
      }
      assertThrows(
          SQLException.class, () -> connect(postgres, "kra_app", "app-second", "kra").close());
      assertThrows(
          SQLException.class,
          () -> connect(postgres, "kra_cdc_state", "cdc-state-second", "kra").close());
      try (var connection =
              connect(postgres, postgres.getUsername(), postgres.getPassword(), "postgres");
          var statement = connection.createStatement()) {
        for (var role : new String[] {"kra_cdc", "kra_cdc_state"}) {
          try (var rows =
              statement.executeQuery(
                  "SELECT rolreplication FROM pg_roles WHERE rolname = '" + role + "'")) {
            assertTrue(rows.next());
            assertEquals(role.equals("kra_cdc"), rows.getBoolean(1));
          }
        }
      }
    }
  }

  private static void assumeDocker() {
    assumeTrue(
        DockerClientFactory.instance().isDockerAvailable(),
        "requires Docker for PostgreSQL Testcontainers");
  }

  private static Connection connect(
      PostgreSQLContainer postgres, String username, String password, String database)
      throws SQLException {
    return DriverManager.getConnection(
        PostgresFixture.jdbcUrl(postgres, database), username, password);
  }
}
