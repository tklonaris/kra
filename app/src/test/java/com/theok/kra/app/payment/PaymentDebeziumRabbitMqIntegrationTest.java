package com.theok.kra.app.payment;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import com.rabbitmq.client.Connection;
import com.theok.kra.app.JavaReferenceArchitectureApplication;
import com.theok.kra.app.testsupport.infrastructure.DebeziumFixture;
import com.theok.kra.app.testsupport.infrastructure.PostgresFixture;
import com.theok.kra.app.testsupport.infrastructure.RabbitMqFixture;
import com.theok.kra.core.payment.domain.PaymentOwnerId;
import com.theok.kra.core.payment.dto.PaymentRequestAcceptance;
import com.theok.kra.core.voucher.dto.VoucherDetails;
import com.theok.kra.platform.database.json.JooqJsonSupport;
import com.theok.kra.shell.payment.commands.PaymentCommands;
import com.theok.kra.shell.payment.commands.SubmitPaymentRequestResult;
import com.theok.kra.shell.voucher.commands.VoucherCreationCommands;
import com.theok.kra.shell.voucher.commands.VoucherRedemptionCommands;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Base64;
import java.util.UUID;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.springframework.boot.WebApplicationType;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.context.ConfigurableApplicationContext;
import org.testcontainers.DockerClientFactory;
import org.testcontainers.containers.Network;
import org.testcontainers.postgresql.PostgreSQLContainer;

/** Verifies one transactional outbox connector routes payment and voucher events. */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class PaymentDebeziumRabbitMqIntegrationTest {
  private static final String PAYMENT_EXCHANGE = "kra.payment.events";
  private static final String VOUCHER_EXCHANGE = "kra.voucher.events";
  private static final PaymentOwnerId PAYMENT_OWNER = new PaymentOwnerId("debezium-test-owner");
  private static final Duration TIMEOUT = Duration.ofSeconds(45);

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
  private Connection connection;
  private PaymentCommands commands;
  private VoucherCreationCommands voucherCreation;
  private VoucherRedemptionCommands voucherRedemption;

  @BeforeAll
  void startInfrastructure() throws Exception {
    assumeTrue(
        DockerClientFactory.instance().isDockerAvailable(),
        "requires Docker for payment Debezium/RabbitMQ integration");
    postgres.start();
    rabbit.start(network);
    rabbit.provisionFanoutExchange(PAYMENT_EXCHANGE);
    rabbit.provisionFanoutExchange(VOUCHER_EXCHANGE);
    PostgresFixture.bootstrap(postgres);
    PostgresFixture.migrate(postgres);
    connection = rabbit.openConnection();
    context =
        new SpringApplicationBuilder(JavaReferenceArchitectureApplication.class)
            .profiles("payments", "test")
            .web(WebApplicationType.NONE)
            .run(
                "--spring.datasource.url=" + PostgresFixture.jdbcUrl(postgres),
                "--spring.datasource.username=" + PostgresFixture.APP_USER,
                "--spring.datasource.password=" + PostgresFixture.APP_PASSWORD,
                "--spring.datasource.hikari.minimum-idle=0",
                "--spring.liquibase.enabled=false",
                "--payments.worker.enabled=false",
                "--payments.api-access.mode=trusted-demo",
                "--payments.stripe.secret-key=sk_test_unused",
                "--payments.stripe.webhook-secret=whsec_test_unused",
                "--payments.stripe.client-secret-encryption-key="
                    + Base64.getEncoder().encodeToString(new byte[32]));
    commands = context.getBean(PaymentCommands.class);
    voucherCreation = context.getBean(VoucherCreationCommands.class);
    voucherRedemption = context.getBean(VoucherRedemptionCommands.class);
  }

  @AfterAll
  void stopInfrastructure() throws Exception {
    if (context != null) context.close();
    if (connection != null) connection.close();
    rabbit.container().stop();
    postgres.stop();
    network.close();
  }

  @Test
  void sharedConnectorRoutesFeatureEventsAndResumesFromOffsets() throws Exception {
    var paymentQueue = "payment-outbox-" + UUID.randomUUID();
    var voucherQueue = "voucher-outbox-" + UUID.randomUUID();
    rabbit.declareBoundQueue(connection, paymentQueue, PAYMENT_EXCHANGE);
    rabbit.declareBoundQueue(connection, voucherQueue, VOUCHER_EXCHANGE);
    var debezium = new DebeziumFixture().withNetwork(network).withNetworkAliases("debezium");
    debezium.start();
    try {
      try {
        debezium.awaitReplicationStream(postgres, TIMEOUT);
      } catch (IllegalStateException failure) {
        throw new IllegalStateException(failure.getMessage() + "\n" + debezium.getLogs(), failure);
      }
      var first = acceptPaymentRequest();
      assertRequestAccepted(
          receive(paymentQueue, first.paymentRequestId()), first.paymentRequestId());
      var voucher = redeemVoucher();
      assertVoucherRedeemed(receive(voucherQueue, voucher.requestId()), voucher);
      try {
        debezium.awaitOffset(postgres, TIMEOUT);
      } catch (IllegalStateException failure) {
        throw new IllegalStateException(failure.getMessage() + "\n" + debezium.getLogs(), failure);
      }
      debezium.stop();
      debezium.awaitReplicationSlotInactive(postgres, TIMEOUT);
      debezium = new DebeziumFixture().withNetwork(network).withNetworkAliases("debezium");
      debezium.start();
      debezium.awaitReplicationStream(postgres, TIMEOUT);
      var second = acceptPaymentRequest();
      assertRequestAccepted(
          receive(paymentQueue, second.paymentRequestId()), second.paymentRequestId());
    } finally {
      debezium.stop();
    }
  }

  private PaymentRequestAcceptance acceptPaymentRequest() {
    var result =
        commands.submitRequest(
            new PaymentCommands.SubmitRequestSpec(
                PAYMENT_OWNER, UUID.randomUUID(), UUID.randomUUID(), 100, "AUD"));
    return ((SubmitPaymentRequestResult.Accepted) result).paymentRequest();
  }

  private RedeemedVoucher redeemVoucher() {
    var voucher = voucherCreation.create(new VoucherCreationCommands.CreateSpec(1));
    var requestId = UUID.randomUUID();
    voucherRedemption.redeem(new VoucherRedemptionCommands.RedeemSpec(requestId, voucher.id()));
    return new RedeemedVoucher(voucher, requestId);
  }

  private String receive(String queue, UUID expectedId) throws Exception {
    return new String(
        rabbit.receiveUntil(connection, queue, expectedId, TIMEOUT).body(), StandardCharsets.UTF_8);
  }

  private void assertRequestAccepted(String body, UUID requestId) throws Exception {
    var event = mapper.readTree(body);
    assertEquals(requestId.toString(), event.required("paymentRequestId").asText());
    assertEquals("PaymentRequestAccepted", event.required("eventType").asText());
    assertNotNull(UUID.fromString(event.required("eventId").asText()));
  }

  private void assertVoucherRedeemed(String body, RedeemedVoucher voucher) throws Exception {
    var event = mapper.readTree(body);
    assertEquals(voucher.details().id().toString(), event.required("voucherId").asText());
    assertEquals(voucher.requestId().toString(), event.required("requestId").asText());
    assertEquals("VoucherRedeemed", event.required("eventType").asText());
    assertNotNull(UUID.fromString(event.required("eventId").asText()));
  }

  private record RedeemedVoucher(VoucherDetails details, UUID requestId) {}
}
