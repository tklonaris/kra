package com.theok.kra.app.payment;

import static com.theok.kra.shell.payment.generated.jooq.Tables.PAYMENT_REQUEST;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import com.stripe.StripeClient;
import com.theok.kra.app.testsupport.payment.PaymentApplicationFixture;
import com.theok.kra.app.testsupport.payment.PaymentWorkflowStripeFake;
import com.theok.kra.shell.payment.crypto.ClientSecretCipher;
import com.theok.kra.shell.payment.workflow.operations.PaymentIntentCreationOperations;
import com.theok.kra.shell.payment.workflow.operations.PaymentLifecycleReconciliationOperations;
import com.theok.kra.shell.payment.workflow.operations.PaymentUncertainIntentRecoveryOperations;
import com.theok.kra.shell.payment.workflow.operations.PaymentWebhookRecoveryOperations;
import com.theok.kra.shell.payment.workflow.operations.PaymentWorkflowActivityOperations;
import com.theok.kra.shell.payment.workflow.stripe.StripePaymentGateway;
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
import org.springframework.boot.WebApplicationType;
import org.testcontainers.DockerClientFactory;

/** Verifies payment controller HTTP binding and problem responses. */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class PaymentHttpIntegrationTest {
  private static final String OWNER_A = "owner-a";
  private static final String OWNER_B = "owner-b";
  private final PaymentApplicationFixture fixture =
      new PaymentApplicationFixture(WebApplicationType.SERVLET);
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
  void paymentEndpointsBindRequestsAndPreserveIdempotency() throws Exception {
    var requestId = UUID.randomUUID();
    var body = paymentRequestBody();
    var first = create(OWNER_A, requestId, body);
    assertEquals("true", first.headers().firstValue("X-Test-Virtual-Thread").orElse(null));
    var firstJson = fixture.objectMapper().readTree(first.body());
    assertEquals(202, first.statusCode(), first.body());
    assertEquals("ACCEPTED", firstJson.required("status").asText());
    assertFalse(firstJson.has("stripePaymentIntentId"));
    assertFalse(firstJson.has("terminalReason"));
    assertFalse(firstJson.has("reconciliationRequired"));
    var paymentRequestId = firstJson.required("paymentRequestId").asText();
    var retry = create(OWNER_A, requestId, body);
    assertEquals(202, retry.statusCode(), retry.body());
    assertEquals(
        paymentRequestId,
        fixture.objectMapper().readTree(retry.body()).required("paymentRequestId").asText());
    var details = ownerRequest(OWNER_A, "/payment-requests/" + paymentRequestId).GET();
    var detailsResponse = send(details);
    assertEquals(200, detailsResponse.statusCode(), detailsResponse.body());
    assertEquals(
        paymentRequestId,
        fixture
            .objectMapper()
            .readTree(detailsResponse.body())
            .required("paymentRequestId")
            .asText());
    assertEquals(
        202,
        send(ownerRequest(OWNER_A, "/payment-requests/" + paymentRequestId + "/setup").GET())
            .statusCode());
    assertEquals(
        202,
        send(ownerRequest(OWNER_A, "/payment-requests/" + paymentRequestId + "/cancellations")
                .POST(HttpRequest.BodyPublishers.noBody()))
            .statusCode());
    assertEquals(
        409,
        send(ownerRequest(OWNER_A, "/payment-requests/" + paymentRequestId + "/setup").GET())
            .statusCode());
  }

  @Test
  void validationAndWebhookSignatureFailuresUseClientErrors() throws Exception {
    var missingPurchaseReference =
        fixture.objectMapper().createObjectNode().put("amountMinor", 100).put("currency", "AUD");
    var missingResponse = create(OWNER_A, UUID.randomUUID(), missingPurchaseReference.toString());
    assertEquals(400, missingResponse.statusCode(), missingResponse.body());
    int requestCount = fixture.jooq().execute(dsl -> dsl.fetchCount(PAYMENT_REQUEST));
    assertEquals(0, requestCount);
    var invalid =
        fixture
            .objectMapper()
            .createObjectNode()
            .put("purchaseReference", UUID.randomUUID().toString())
            .put("amountMinor", 100)
            .put("currency", "USD")
            .toString();
    var response = create(OWNER_A, UUID.randomUUID(), invalid);
    assertEquals(400, response.statusCode(), response.body());
    assertEquals(
        "request-failed",
        fixture.objectMapper().readTree(response.body()).required("code").asText());
    var webhook =
        send(
            HttpRequest.newBuilder(
                    URI.create(fixture.applicationUrl() + "/payment-requests/stripe/webhook"))
                .header("Stripe-Signature", "invalid")
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString("{}")));
    assertEquals(400, webhook.statusCode(), webhook.body());
  }

  @Test
  void endpointsScopeReadsWritesAndIdempotencyToAuthenticatedOwner() throws Exception {
    var requestId = UUID.randomUUID();
    var body = paymentRequestBody();
    var ownerA = create(OWNER_A, requestId, body);
    assertEquals(202, ownerA.statusCode(), ownerA.body());
    var paymentRequestId =
        fixture.objectMapper().readTree(ownerA.body()).required("paymentRequestId").asText();
    assertEquals(
        404,
        send(ownerRequest(OWNER_B, "/payment-requests/" + paymentRequestId).GET()).statusCode());
    assertEquals(
        404,
        send(ownerRequest(OWNER_B, "/payment-requests/" + paymentRequestId + "/setup").GET())
            .statusCode());
    assertEquals(
        404,
        send(ownerRequest(OWNER_B, "/payment-requests/" + paymentRequestId + "/cancellations")
                .POST(HttpRequest.BodyPublishers.noBody()))
            .statusCode());
    var ownerB = create(OWNER_B, requestId, body);
    assertEquals(202, ownerB.statusCode(), ownerB.body());
    assertFalse(
        paymentRequestId.equals(
            fixture.objectMapper().readTree(ownerB.body()).required("paymentRequestId").asText()));
    var unauthenticated =
        send(
            HttpRequest.newBuilder(
                    URI.create(fixture.applicationUrl() + "/payment-requests/" + paymentRequestId))
                .GET());
    assertEquals(401, unauthenticated.statusCode(), unauthenticated.body());
  }

  @Test
  void setupIsUnavailableWhileProviderReconciliationIsActive() throws Exception {
    var accepted = create(OWNER_A, UUID.randomUUID(), paymentRequestBody());
    var requestId =
        UUID.fromString(
            fixture.objectMapper().readTree(accepted.body()).required("paymentRequestId").asText());
    var operations = workflowOperations(new PaymentWorkflowStripeFake().client());
    operations.initialise(requestId);
    operations.requireReconciliation(requestId, "temporary provider uncertainty");
    assertEquals(
        409,
        send(ownerRequest(OWNER_A, "/payment-requests/" + requestId + "/setup").GET())
            .statusCode());
  }

  @Test
  void operationalRetryRequiresScopeAndEnqueuesFailedRequests() throws Exception {
    var accepted = create(OWNER_A, UUID.randomUUID(), paymentRequestBody());
    var requestId =
        UUID.fromString(
            fixture.objectMapper().readTree(accepted.body()).required("paymentRequestId").asText());
    fixture
        .jooq()
        .execute(
            dsl ->
                dsl.update(PAYMENT_REQUEST)
                    .set(PAYMENT_REQUEST.STATUS, "FAILED")
                    .where(PAYMENT_REQUEST.ID.eq(requestId))
                    .execute());
    assertEquals(401, retry(requestId, null).statusCode());
    assertEquals(403, retry(requestId, OWNER_A).statusCode());
    assertEquals(202, retry(requestId, "payment-operator").statusCode());
    assertEquals(
        1, fixture.database().paymentRequestOutboxCount(requestId, "PaymentRetryRequested"));
  }

  private PaymentWorkflowActivityOperations workflowOperations(StripeClient stripeClient) {
    var workflow = fixture.workflowTransactions();
    var stripe = new StripePaymentGateway(stripeClient);
    var cipher = new ClientSecretCipher(new byte[32]);
    var lifecycle = new PaymentLifecycleReconciliationOperations(workflow, stripe);
    var recovery = new PaymentUncertainIntentRecoveryOperations(workflow, stripe, cipher);
    return new PaymentWorkflowActivityOperations(
        workflow,
        new PaymentIntentCreationOperations(workflow, stripe, cipher, lifecycle, recovery),
        new PaymentWebhookRecoveryOperations(workflow, lifecycle, recovery),
        lifecycle,
        fixture.eventPersister());
  }

  private HttpResponse<String> create(String owner, UUID requestId, String body) throws Exception {
    return send(
        ownerRequest(owner, "/payment-requests")
            .header("Idempotency-Key", requestId.toString())
            .header("Content-Type", "application/json")
            .POST(HttpRequest.BodyPublishers.ofString(body)));
  }

  private HttpResponse<String> retry(UUID requestId, String bearerToken) throws Exception {
    var request =
        HttpRequest.newBuilder(
                URI.create(
                    fixture.applicationUrl()
                        + "/internal/payment-requests/"
                        + requestId
                        + "/retries"))
            .header("Content-Type", "application/json")
            .POST(
                HttpRequest.BodyPublishers.ofString(
                    fixture
                        .objectMapper()
                        .createObjectNode()
                        .put("reason", "operator recovery")
                        .toString()));
    if (bearerToken != null) request.header("Authorization", "Bearer " + bearerToken);
    return send(request);
  }

  private HttpRequest.Builder ownerRequest(String owner, String path) {
    return HttpRequest.newBuilder(URI.create(fixture.applicationUrl() + path))
        .header("Authorization", "Bearer " + owner);
  }

  private String paymentRequestBody() {
    return fixture
        .objectMapper()
        .createObjectNode()
        .put("purchaseReference", UUID.randomUUID().toString())
        .put("amountMinor", 100)
        .put("currency", "AUD")
        .toString();
  }

  private HttpResponse<String> send(HttpRequest.Builder request) throws Exception {
    return http.send(request.build(), HttpResponse.BodyHandlers.ofString());
  }
}
