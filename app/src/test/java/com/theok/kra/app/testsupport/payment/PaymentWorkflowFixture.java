package com.theok.kra.app.testsupport.payment;

import com.theok.kra.app.testsupport.infrastructure.PostgresFixture;
import com.theok.kra.app.testsupport.infrastructure.RabbitMqFixture;
import com.theok.kra.platform.database.json.JooqJsonSupport;
import io.grpc.StatusRuntimeException;
import io.temporal.api.workflowservice.v1.DescribeNamespaceRequest;
import io.temporal.serviceclient.WorkflowServiceStubs;
import io.temporal.serviceclient.WorkflowServiceStubsOptions;
import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.Network;
import org.testcontainers.containers.wait.strategy.Wait;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.utility.DockerImageName;

/** PostgreSQL, RabbitMQ, and Temporal for payment worker end-to-end tests. */
public final class PaymentWorkflowFixture implements AutoCloseable {
  public static final String PAYMENT_EVENTS_EXCHANGE = "kra.payment.events";
  private static final String TEMPORAL_NAMESPACE = "kra";
  private static final Duration NAMESPACE_WAIT_TIMEOUT = Duration.ofSeconds(30);
  private static final Duration NAMESPACE_POLL_INTERVAL = Duration.ofMillis(100);

  private final Network network = Network.newNetwork();
  private final PostgreSQLContainer postgres =
      new PostgreSQLContainer("postgres:18.6").withNetwork(network).withNetworkAliases("postgres");
  private final RabbitMqFixture rabbit = new RabbitMqFixture();
  private final TemporalContainer temporal = new TemporalContainer(network);

  public PostgreSQLContainer postgres() {
    return postgres;
  }

  public String jdbcUrl() {
    return PostgresFixture.jdbcUrl(postgres);
  }

  public String rabbitHost() {
    return rabbit.container().getHost();
  }

  public int rabbitPort() {
    return rabbit.container().getMappedPort(5672);
  }

  public String temporalAddress() {
    return temporal.getHost() + ":" + temporal.getMappedPort(7233);
  }

  public void start() throws Exception {
    postgres.start();
    PostgresFixture.bootstrap(postgres);
    PostgresFixture.migrate(postgres);
    rabbit.start(network);
    rabbit.provisionFanoutExchange(PAYMENT_EVENTS_EXCHANGE);
    temporal.start();
    awaitTemporalNamespace();
  }

  public void publishPaymentConsumerEvent(
      UUID consumerEventId, UUID paymentRequestId, UUID paymentId, String eventType)
      throws Exception {
    publishPaymentConsumerEvent(consumerEventId, paymentRequestId, paymentId, eventType, null);
  }

  public void publishPaymentConsumerEvent(
      UUID consumerEventId,
      UUID paymentRequestId,
      UUID paymentId,
      String eventType,
      String stripeEventId)
      throws Exception {
    var mapper = JooqJsonSupport.objectMapper();
    var payload =
        mapper
            .createObjectNode()
            .put("eventId", consumerEventId.toString())
            .put("paymentRequestId", paymentRequestId.toString())
            .put("eventType", eventType);
    if (paymentId != null) payload.put("paymentId", paymentId.toString());
    if (stripeEventId != null) payload.put("stripeEventId", stripeEventId);
    try (var connection = rabbit.openConnection();
        var channel = connection.createChannel()) {
      channel.basicPublish(PAYMENT_EVENTS_EXCHANGE, "", null, mapper.writeValueAsBytes(payload));
    }
  }

  @Override
  public void close() {
    temporal.stop();
    rabbit.container().stop();
    postgres.stop();
    network.close();
  }

  private void awaitTemporalNamespace() throws InterruptedException {
    var service =
        WorkflowServiceStubs.newServiceStubs(
            WorkflowServiceStubsOptions.newBuilder().setTarget(temporalAddress()).build());
    try {
      var deadline = Instant.now().plus(NAMESPACE_WAIT_TIMEOUT);
      while (Instant.now().isBefore(deadline)) {
        try {
          service
              .blockingStub()
              .withDeadlineAfter(1, TimeUnit.SECONDS)
              .describeNamespace(
                  DescribeNamespaceRequest.newBuilder().setNamespace(TEMPORAL_NAMESPACE).build());
          return;
        } catch (StatusRuntimeException unavailable) {
          Thread.sleep(NAMESPACE_POLL_INTERVAL);
        }
      }
      throw new IllegalStateException(
          "Temporal namespace " + TEMPORAL_NAMESPACE + " was not ready");
    } finally {
      service.shutdown();
    }
  }

  private static final class TemporalContainer extends GenericContainer<TemporalContainer> {
    private TemporalContainer(Network network) {
      super(DockerImageName.parse("temporalio/auto-setup:1.29.7"));
      withNetwork(network);
      withNetworkAliases("temporal");
      withExposedPorts(7233);
      withEnv(
          Map.of(
              "DB",
              "postgres12",
              "DB_PORT",
              "5432",
              "POSTGRES_SEEDS",
              "postgres",
              "POSTGRES_USER",
              "temporal",
              "POSTGRES_PWD",
              PostgresFixture.TEMPORAL_PASSWORD,
              "DBNAME",
              "temporal",
              "VISIBILITY_DBNAME",
              "temporal_visibility",
              "SKIP_DB_CREATE",
              "true",
              "DEFAULT_NAMESPACE",
              "kra"));
      waitingFor(Wait.forListeningPort());
      withStartupTimeout(Duration.ofMinutes(2));
    }
  }
}
