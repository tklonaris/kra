package com.theok.kra.app.testsupport.infrastructure;

import java.nio.file.Path;
import java.sql.DriverManager;
import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import java.util.function.BooleanSupplier;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.utility.DockerImageName;
import org.testcontainers.utility.MountableFile;

/** Debezium Server container and PostgreSQL readiness checks for outbox tests. */
public final class DebeziumFixture extends GenericContainer<DebeziumFixture> {
  public static final String SLOT_NAME = "kra_outbox_slot";
  private static final Duration POLL_INTERVAL = Duration.ofMillis(100);

  private final String slotName;
  private final String offsetStorageTable;

  public DebeziumFixture() {
    this(
        InfrastructureFiles.debeziumConfiguration(),
        SLOT_NAME,
        "kra_outbox_publication",
        "kra.debezium_offset_storage");
  }

  public DebeziumFixture(
      Path configuration, String slotName, String publicationName, String offsetStorageTable) {
    super(DockerImageName.parse("quay.io/debezium/server:3.7.1.Final"));
    this.slotName = slotName;
    this.offsetStorageTable = offsetStorageTable;
    withCopyFileToContainer(
        MountableFile.forHostPath(configuration), "/debezium/config/application.properties");
    withEnv(
        Map.of(
            "KRA_DB_NAME", PostgresFixture.DATABASE,
            "KRA_CDC_USER", PostgresFixture.CDC_USER,
            "KRA_CDC_PASSWORD", PostgresFixture.CDC_PASSWORD,
            "KRA_CDC_STATE_USER", PostgresFixture.CDC_STATE_USER,
            "KRA_CDC_STATE_PASSWORD", PostgresFixture.CDC_STATE_PASSWORD,
            "KRA_CDC_PUBLICATION", publicationName,
            "KRA_CDC_SLOT_NAME", slotName,
            "KRA_RABBITMQ_USER", RabbitMqFixture.USER,
            "KRA_RABBITMQ_PASSWORD", RabbitMqFixture.PASSWORD));
  }

  public void awaitReplicationStream(PostgreSQLContainer postgres, Duration timeout) {
    await(
        "Debezium did not activate the PostgreSQL replication slot",
        timeout,
        () -> replicationSlotActive(postgres, true));
  }

  public void awaitReplicationSlotInactive(PostgreSQLContainer postgres, Duration timeout) {
    await(
        "Debezium did not retain an inactive PostgreSQL replication slot",
        timeout,
        () -> replicationSlotActive(postgres, false));
  }

  public void awaitOffset(PostgreSQLContainer postgres, Duration timeout) {
    await(
        "Debezium did not persist a PostgreSQL offset",
        timeout,
        () -> {
          try (var connection =
                  DriverManager.getConnection(
                      PostgresFixture.jdbcUrl(postgres),
                      PostgresFixture.CDC_STATE_USER,
                      PostgresFixture.CDC_STATE_PASSWORD);
              var statement = connection.createStatement();
              var rows = statement.executeQuery("SELECT count(*) FROM " + offsetStorageTable)) {
            return rows.next() && rows.getInt(1) > 0;
          } catch (Exception failure) {
            throw new IllegalStateException(failure);
          }
        });
  }

  private boolean replicationSlotActive(PostgreSQLContainer postgres, boolean expected) {
    try (var connection =
            DriverManager.getConnection(
                PostgresFixture.jdbcUrl(postgres), postgres.getUsername(), postgres.getPassword());
        var statement =
            connection.prepareStatement(
                "SELECT active FROM pg_replication_slots WHERE slot_name = ?")) {
      statement.setString(1, slotName);
      try (var rows = statement.executeQuery()) {
        return rows.next() && rows.getBoolean(1) == expected;
      }
    } catch (Exception failure) {
      throw new IllegalStateException(failure);
    }
  }

  private static void await(String message, Duration timeout, BooleanSupplier condition) {
    var deadline = Instant.now().plus(timeout);
    while (Instant.now().isBefore(deadline)) {
      if (condition.getAsBoolean()) return;
      try {
        Thread.sleep(POLL_INTERVAL);
      } catch (InterruptedException interrupted) {
        Thread.currentThread().interrupt();
        throw new IllegalStateException(interrupted);
      }
    }
    throw new IllegalStateException(message);
  }
}
