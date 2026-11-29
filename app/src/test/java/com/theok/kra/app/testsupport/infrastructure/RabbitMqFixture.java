package com.theok.kra.app.testsupport.infrastructure;

import com.rabbitmq.client.AMQP;
import com.rabbitmq.client.Connection;
import com.rabbitmq.client.ConnectionFactory;
import com.theok.kra.platform.database.json.JooqJsonSupport;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import java.util.UUID;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.Network;
import org.testcontainers.containers.wait.strategy.Wait;
import org.testcontainers.utility.DockerImageName;

/** RabbitMQ container and transport operations used by end-to-end tests. */
public final class RabbitMqFixture {
  public static final String USER = "kra";
  public static final String PASSWORD = "rabbit-password";
  private static final Duration POLL_INTERVAL = Duration.ofMillis(100);

  private final RabbitContainer container = new RabbitContainer();

  public GenericContainer<?> container() {
    return container;
  }

  public void start(Network network) {
    container.withNetwork(network).withNetworkAliases("rabbitmq").start();
  }

  public void provisionFanoutExchange(String exchange) throws Exception {
    var credentials =
        Base64.getEncoder()
            .encodeToString((USER + ":" + PASSWORD).getBytes(StandardCharsets.UTF_8));
    var definition =
        JooqJsonSupport.objectMapper()
            .createObjectNode()
            .put("type", "fanout")
            .put("durable", true)
            .put("auto_delete", false)
            .put("internal", false)
            .set("arguments", JooqJsonSupport.objectMapper().createObjectNode())
            .toString();
    var request =
        HttpRequest.newBuilder(
                URI.create(
                    "http://"
                        + container.getHost()
                        + ":"
                        + container.getMappedPort(15672)
                        + "/api/exchanges/%2F/"
                        + exchange))
            .header("Authorization", "Basic " + credentials)
            .header("Content-Type", "application/json")
            .PUT(HttpRequest.BodyPublishers.ofString(definition))
            .build();
    var response =
        HttpClient.newBuilder()
            .version(HttpClient.Version.HTTP_1_1)
            .build()
            .send(request, HttpResponse.BodyHandlers.discarding());
    if (response.statusCode() != 201 && response.statusCode() != 204) {
      throw new IllegalStateException(
          "Exchange declaration failed with HTTP " + response.statusCode());
    }
  }

  public Connection openConnection() throws Exception {
    var factory = new ConnectionFactory();
    factory.setHost(container.getHost());
    factory.setPort(container.getMappedPort(5672));
    factory.setUsername(USER);
    factory.setPassword(PASSWORD);
    factory.setAutomaticRecoveryEnabled(false);
    return factory.newConnection();
  }

  public void declareBoundQueue(Connection connection, String queue, String exchange)
      throws Exception {
    try (var channel = connection.createChannel()) {
      channel.queueDeclare(queue, true, false, false, null);
      channel.queueBind(queue, exchange, "");
    }
  }

  public Delivery receiveUntil(
      Connection connection, String queue, UUID expectedRequestId, Duration timeout)
      throws Exception {
    var deadline = Instant.now().plus(timeout);
    try (var channel = connection.createChannel()) {
      while (Instant.now().isBefore(deadline)) {
        var delivery = channel.basicGet(queue, true);
        if (delivery != null
            && (expectedRequestId == null
                || new String(delivery.getBody(), StandardCharsets.UTF_8)
                    .contains(expectedRequestId.toString()))) {
          return new Delivery(delivery.getProps(), delivery.getBody());
        }
        Thread.sleep(POLL_INTERVAL);
      }
    }
    throw new IllegalStateException(
        "Timed out waiting for %s on %s".formatted(expectedRequestId, queue));
  }

  public record Delivery(AMQP.BasicProperties properties, byte[] body) {}

  private static final class RabbitContainer extends GenericContainer<RabbitContainer> {
    private RabbitContainer() {
      super(DockerImageName.parse("rabbitmq:4.4.0-management"));
      withExposedPorts(5672, 15672);
      waitingFor(Wait.forLogMessage(".*Server startup complete.*", 1));
      withEnv("RABBITMQ_DEFAULT_USER", USER);
      withEnv("RABBITMQ_DEFAULT_PASS", PASSWORD);
    }
  }
}
