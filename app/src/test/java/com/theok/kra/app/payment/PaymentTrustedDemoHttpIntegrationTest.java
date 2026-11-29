package com.theok.kra.app.payment;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import com.theok.kra.app.testsupport.payment.PaymentApplicationFixture;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.UUID;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.testcontainers.DockerClientFactory;

/** Verifies the deliberate local/test single-owner HTTP mode. */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class PaymentTrustedDemoHttpIntegrationTest {
  private final PaymentApplicationFixture fixture = PaymentApplicationFixture.trustedDemoHttp();
  private final HttpClient http = HttpClient.newHttpClient();

  @BeforeAll
  void startApplication() throws Exception {
    assumeTrue(
        DockerClientFactory.instance().isDockerAvailable(),
        "requires Docker for PostgreSQL Testcontainers");
    fixture.start();
  }

  @AfterAll
  void stopApplication() {
    fixture.close();
  }

  @BeforeEach
  void resetDatabase() throws Exception {
    fixture.database().reset();
  }

  @Test
  void trustedDemoUsesLocalDefaultOwnerWithoutBearerToken() throws Exception {
    var body =
        fixture
            .objectMapper()
            .createObjectNode()
            .put("purchaseReference", UUID.randomUUID().toString())
            .put("amountMinor", 100)
            .put("currency", "AUD")
            .toString();
    var create =
        send(
            HttpRequest.newBuilder(URI.create(fixture.applicationUrl() + "/payment-requests"))
                .header("Idempotency-Key", UUID.randomUUID().toString())
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(body)));
    assertEquals(202, create.statusCode(), create.body());
    var requestId =
        fixture.objectMapper().readTree(create.body()).required("paymentRequestId").asText();
    var details =
        send(
            HttpRequest.newBuilder(
                    URI.create(fixture.applicationUrl() + "/payment-requests/" + requestId))
                .GET());
    assertEquals(200, details.statusCode(), details.body());
    assertEquals(
        requestId,
        fixture.objectMapper().readTree(details.body()).required("paymentRequestId").asText());
    var setup =
        send(
            HttpRequest.newBuilder(
                    URI.create(
                        fixture.applicationUrl() + "/payment-requests/" + requestId + "/setup"))
                .GET());
    assertEquals(202, setup.statusCode(), setup.body());
    var cancellation =
        send(
            HttpRequest.newBuilder(
                    URI.create(
                        fixture.applicationUrl()
                            + "/payment-requests/"
                            + requestId
                            + "/cancellations"))
                .POST(HttpRequest.BodyPublishers.noBody()));
    assertEquals(202, cancellation.statusCode(), cancellation.body());
  }

  private HttpResponse<String> send(HttpRequest.Builder request) throws Exception {
    return http.send(request.build(), HttpResponse.BodyHandlers.ofString());
  }
}
