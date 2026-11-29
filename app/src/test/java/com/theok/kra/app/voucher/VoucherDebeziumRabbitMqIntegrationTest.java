package com.theok.kra.app.voucher;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import com.rabbitmq.client.AMQP;
import com.rabbitmq.client.Connection;
import com.theok.kra.app.JavaReferenceArchitectureApplication;
import com.theok.kra.app.testsupport.infrastructure.DebeziumFixture;
import com.theok.kra.app.testsupport.infrastructure.PostgresFixture;
import com.theok.kra.app.testsupport.infrastructure.RabbitMqFixture;
import com.theok.kra.app.testsupport.voucher.VoucherHttpClient;
import com.theok.kra.platform.database.json.JooqJsonSupport;
import java.nio.charset.StandardCharsets;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.time.Duration;
import java.util.HashSet;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.springframework.boot.WebApplicationType;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.boot.web.server.context.WebServerApplicationContext;
import org.springframework.context.ConfigurableApplicationContext;
import org.testcontainers.DockerClientFactory;
import org.testcontainers.containers.Network;
import org.testcontainers.postgresql.PostgreSQLContainer;

@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class VoucherDebeziumRabbitMqIntegrationTest {
  private static final String EXCHANGE = "kra.voucher.events";
  private static final Duration RECEIVE_TIMEOUT = Duration.ofSeconds(45);
  private final Network network = Network.newNetwork();
  private final PostgreSQLContainer postgres =
      new PostgreSQLContainer("postgres:18.6")
          .withNetwork(network)
          .withNetworkAliases("postgres")
          .withCommand(
              "postgres",
              "-c",
              "wal_level=logical",
              "-c",
              "max_replication_slots=4",
              "-c",
              "max_wal_senders=4");
  private final RabbitMqFixture rabbit = new RabbitMqFixture();
  private final com.fasterxml.jackson.databind.ObjectMapper mapper = JooqJsonSupport.objectMapper();
  private ConfigurableApplicationContext context;
  private Connection rabbitConnection;
  private VoucherHttpClient voucherHttp;

  @BeforeAll
  void startInfrastructure() throws Exception {
    assumeTrue(
        DockerClientFactory.instance().isDockerAvailable(),
        "requires Docker for Debezium/RabbitMQ integration");
    postgres.start();
    rabbit.start(network);
    rabbit.provisionFanoutExchange(EXCHANGE);
    PostgresFixture.bootstrap(postgres);
    PostgresFixture.migrate(postgres);
    verifyStateRole();
    rabbitConnection = rabbit.openConnection();
    context =
        new SpringApplicationBuilder(JavaReferenceArchitectureApplication.class)
            .web(WebApplicationType.SERVLET)
            .run(
                "--spring.datasource.url=" + PostgresFixture.jdbcUrl(postgres),
                "--spring.datasource.username=" + PostgresFixture.APP_USER,
                "--spring.datasource.password=" + PostgresFixture.APP_PASSWORD,
                "--spring.datasource.hikari.minimum-idle=0",
                "--spring.liquibase.enabled=false",
                "--server.port=0");
    voucherHttp =
        new VoucherHttpClient(
            "http://localhost:" + ((WebServerApplicationContext) context).getWebServer().getPort());
  }

  @AfterAll
  void stopInfrastructure() throws Exception {
    if (context != null) context.close();
    if (rabbitConnection != null) rabbitConnection.close();
    rabbit.container().stop();
    postgres.stop();
    network.close();
  }

  @Test
  void debeziumFansOutRedemptionJsonAndResumesFromOffsets() throws Exception {
    var firstQueue = "voucher-redemption-first-" + UUID.randomUUID();
    var secondQueue = "voucher-redemption-second-" + UUID.randomUUID();
    rabbit.declareBoundQueue(rabbitConnection, firstQueue, EXCHANGE);
    rabbit.declareBoundQueue(rabbitConnection, secondQueue, EXCHANGE);
    var debezium = new DebeziumFixture().withNetwork(network).withNetworkAliases("debezium");
    debezium.start();
    try {
      debezium.awaitReplicationStream(postgres, RECEIVE_TIMEOUT);
      var firstVoucher = voucherHttp.create();
      var firstRequestId = UUID.randomUUID();
      voucherHttp.redeem(firstVoucher.id(), firstRequestId);
      var firstFromFirstQueue = receive(firstQueue);
      var firstFromSecondQueue = receive(secondQueue);
      assertVoucherRedeemed(firstFromFirstQueue, firstVoucher.id(), firstRequestId);
      assertVoucherRedeemed(firstFromSecondQueue, firstVoucher.id(), firstRequestId);
      assertEquals(firstFromFirstQueue.body().eventId(), firstFromSecondQueue.body().eventId());
      debezium.awaitOffset(postgres, RECEIVE_TIMEOUT);
      debezium.stop();
      debezium.awaitReplicationSlotInactive(postgres, RECEIVE_TIMEOUT);
      debezium = new DebeziumFixture().withNetwork(network).withNetworkAliases("debezium");
      debezium.start();
      debezium.awaitReplicationStream(postgres, RECEIVE_TIMEOUT);
      var secondVoucher = voucherHttp.create();
      var secondRequestId = UUID.randomUUID();
      voucherHttp.redeem(secondVoucher.id(), secondRequestId);
      assertVoucherRedeemed(
          receiveUntil(firstQueue, secondRequestId), secondVoucher.id(), secondRequestId);
      assertVoucherRedeemed(
          receiveUntil(secondQueue, secondRequestId), secondVoucher.id(), secondRequestId);
    } finally {
      debezium.stop();
    }
  }

  private ReceivedEvent receive(String queue) throws Exception {
    return receiveUntil(queue, null);
  }

  private ReceivedEvent receiveUntil(String queue, UUID expectedRequestId) throws Exception {
    var delivery = rabbit.receiveUntil(rabbitConnection, queue, expectedRequestId, RECEIVE_TIMEOUT);
    return receivedEvent(delivery.properties(), delivery.body());
  }

  private ReceivedEvent receivedEvent(AMQP.BasicProperties properties, byte[] body)
      throws Exception {
    var json = mapper.readTree(new String(body, StandardCharsets.UTF_8));
    var fields = new HashSet<String>();
    json.fieldNames().forEachRemaining(fields::add);
    assertEquals(java.util.Set.of("eventId", "voucherId", "requestId", "eventType"), fields);
    var event =
        new EventBody(
            UUID.fromString(json.required("eventId").asText()),
            UUID.fromString(json.required("voucherId").asText()),
            UUID.fromString(json.required("requestId").asText()),
            json.required("eventType").asText());
    return new ReceivedEvent(event, properties.getHeaders(), properties.getDeliveryMode());
  }

  private void assertVoucherRedeemed(ReceivedEvent event, UUID voucherId, UUID requestId) {
    assertEquals("\"" + event.body().eventId() + "\"", headerText(event.headers(), "id"));
    assertEquals("\"VoucherRedeemed\"", headerText(event.headers(), "eventType"));
    var occurredAt = headerText(event.headers(), "occurredAt");
    assertNotNull(occurredAt);
    assertTrue(occurredAt.startsWith("\""));
    assertEquals(2, event.deliveryMode());
    assertEquals(voucherId, event.body().voucherId());
    assertEquals(requestId, event.body().requestId());
    assertEquals("VoucherRedeemed", event.body().eventType());
  }

  private static String headerText(Map<String, Object> headers, String name) {
    var value = headers == null ? null : headers.get(name);
    if (value == null) return null;
    return value instanceof byte[] bytes
        ? new String(bytes, StandardCharsets.UTF_8)
        : value.toString();
  }

  private void verifyStateRole() throws SQLException {
    try (var connection =
            DriverManager.getConnection(
                PostgresFixture.jdbcUrl(postgres),
                PostgresFixture.CDC_STATE_USER,
                PostgresFixture.CDC_STATE_PASSWORD);
        var statement = connection.createStatement()) {
      try (var rows = statement.executeQuery("SELECT count(*) FROM kra.debezium_offset_storage")) {
        assertTrue(rows.next());
      }
      assertThrows(
          SQLException.class,
          () -> statement.executeQuery("SELECT count(*) FROM kra.voucher_outbox"));
    }
  }

  private record EventBody(UUID eventId, UUID voucherId, UUID requestId, String eventType) {}

  private record ReceivedEvent(EventBody body, Map<String, Object> headers, Integer deliveryMode) {}
}
