package com.theok.kra.app.testsupport.infrastructure;

import java.sql.DriverManager;
import liquibase.Contexts;
import liquibase.LabelExpression;
import liquibase.Liquibase;
import liquibase.database.DatabaseFactory;
import liquibase.database.jvm.JdbcConnection;
import liquibase.resource.ClassLoaderResourceAccessor;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.utility.MountableFile;

/** PostgreSQL setup shared by application integration tests. */
public final class PostgresFixture {
  public static final String DATABASE = "kra";
  public static final String MIGRATOR_USER = "kra_migrator";
  public static final String MIGRATOR_PASSWORD = "migrator-password";
  public static final String APP_USER = "kra_app";
  public static final String APP_PASSWORD = "app-password";
  public static final String CDC_USER = "kra_cdc";
  public static final String CDC_PASSWORD = "cdc-password";
  public static final String CDC_STATE_USER = "kra_cdc_state";
  public static final String CDC_STATE_PASSWORD = "cdc-state-password";
  public static final String TEMPORAL_PASSWORD = "temporal-password";

  private PostgresFixture() {}

  public static void bootstrap(PostgreSQLContainer postgres) throws Exception {
    bootstrap(
        postgres,
        new BootstrapPasswords(
            MIGRATOR_PASSWORD, APP_PASSWORD, CDC_PASSWORD, CDC_STATE_PASSWORD, TEMPORAL_PASSWORD));
  }

  public static void bootstrap(PostgreSQLContainer postgres, BootstrapPasswords passwords)
      throws Exception {
    postgres.copyFileToContainer(
        MountableFile.forHostPath(InfrastructureFiles.postgresBootstrapSql()), "/tmp/init.sql");
    var result =
        postgres.execInContainer(
            "psql",
            "--username=" + postgres.getUsername(),
            "--dbname=postgres",
            "--set=kra_migrator_password=" + passwords.migrator(),
            "--set=kra_app_password=" + passwords.app(),
            "--set=kra_cdc_password=" + passwords.cdc(),
            "--set=kra_cdc_state_password=" + passwords.cdcState(),
            "--set=kra_temporal_password=" + passwords.temporal(),
            "--file=/tmp/init.sql");
    if (result.getExitCode() != 0) throw new IllegalStateException(result.getStderr());
  }

  public static void migrate(PostgreSQLContainer postgres) throws Exception {
    migrate(postgres, "db/changelog/app-master.yaml");
  }

  public static void migrate(PostgreSQLContainer postgres, String changelog) throws Exception {
    try (var connection =
        DriverManager.getConnection(jdbcUrl(postgres), MIGRATOR_USER, MIGRATOR_PASSWORD)) {
      var database =
          DatabaseFactory.getInstance()
              .findCorrectDatabaseImplementation(new JdbcConnection(connection));
      database.setDefaultSchemaName("kra");
      new Liquibase(changelog, new ClassLoaderResourceAccessor(), database)
          .update(new Contexts(), new LabelExpression());
    }
  }

  public static String jdbcUrl(PostgreSQLContainer postgres) {
    return jdbcUrl(postgres, DATABASE);
  }

  public static String jdbcUrl(PostgreSQLContainer postgres, String database) {
    var url =
        postgres.getJdbcUrl().substring(0, postgres.getJdbcUrl().lastIndexOf('/')) + "/" + database;
    return DATABASE.equals(database) ? url + "?currentSchema=kra" : url;
  }

  public record BootstrapPasswords(
      String migrator, String app, String cdc, String cdcState, String temporal) {}
}
