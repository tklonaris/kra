package com.theok.kra.app.testsupport.payment;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import com.theok.kra.app.JavaReferenceArchitectureApplication;
import com.theok.kra.app.testsupport.infrastructure.PostgresFixture;
import com.theok.kra.app.testsupport.infrastructure.RabbitMqFixture;
import com.theok.kra.core.payment.domain.PaymentOwnerId;
import com.theok.kra.core.payment.domain.PaymentStatus;
import com.theok.kra.core.payment.dto.PaymentRequestAcceptance;
import com.theok.kra.platform.database.TransactionalJooqExecutor;
import com.theok.kra.shell.payment.commands.CancelPaymentResult;
import com.theok.kra.shell.payment.commands.PaymentCommands;
import com.theok.kra.shell.payment.commands.PaymentWebhookCommands;
import com.theok.kra.shell.payment.commands.SubmitPaymentRequestResult;
import com.theok.kra.shell.payment.persistence.delivery.PaymentConsumerEventStatus;
import com.theok.kra.shell.payment.persistence.delivery.WebhookAcceptance;
import com.theok.kra.shell.payment.queries.PaymentQueries;
import io.temporal.api.enums.v1.WorkflowExecutionStatus;
import io.temporal.client.WorkflowClient;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import java.util.LinkedHashSet;
import java.util.UUID;
import java.util.function.BooleanSupplier;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.springframework.boot.WebApplicationType;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.context.ConfigurableApplicationContext;
import org.testcontainers.DockerClientFactory;

/** Shared application lifecycle and eventual-consistency assertions for broker tests. */
public abstract class PaymentWorkflowRuntimeIntegrationTestSupport {
  private static final Duration WAIT_TIMEOUT = Duration.ofSeconds(45);
  private static final Duration POLL_INTERVAL = Duration.ofMillis(100);

  private final PaymentOwnerId paymentOwner = new PaymentOwnerId("workflow-test-owner");
  protected final PaymentWorkflowFixture fixture = new PaymentWorkflowFixture();
  private final LinkedHashSet<UUID> paymentRequestIds = new LinkedHashSet<>();
  private ConfigurableApplicationContext context;
  private PaymentCommands commands;
  private PaymentWebhookCommands webhookCommands;
  private PaymentQueries queries;
  private PaymentDatabaseFixture database;
  protected PaymentWorkflowStripeFake stripe;
  private WorkflowClient temporal;

  @BeforeAll
  void startApplication() throws Exception {
    assumeTrue(
        DockerClientFactory.instance().isDockerAvailable(),
        "requires Docker for PostgreSQL, RabbitMQ, and Temporal Testcontainers");
    fixture.start();
    context =
        new SpringApplicationBuilder(
                JavaReferenceArchitectureApplication.class,
                PaymentWorkflowStripeTestConfiguration.class)
            .profiles("payments", "test")
            .web(WebApplicationType.NONE)
            .run(
                "--spring.datasource.url=" + fixture.jdbcUrl(),
                "--spring.datasource.username=" + PostgresFixture.APP_USER,
                "--spring.datasource.password=" + PostgresFixture.APP_PASSWORD,
                "--spring.datasource.hikari.minimum-idle=0",
                "--spring.liquibase.enabled=false",
                "--spring.rabbitmq.host=" + fixture.rabbitHost(),
                "--spring.rabbitmq.port=" + fixture.rabbitPort(),
                "--spring.rabbitmq.username=" + RabbitMqFixture.USER,
                "--spring.rabbitmq.password=" + RabbitMqFixture.PASSWORD,
                "--temporal.address=" + fixture.temporalAddress(),
                "--temporal.namespace=kra",
                "--payments.stripe.secret-key=sk_test_unused",
                "--payments.stripe.webhook-secret=whsec_test_unused",
                "--payments.stripe.client-secret-encryption-key="
                    + Base64.getEncoder().encodeToString(new byte[32]),
                "--payments.worker.enabled=true",
                "--payments.api-access.mode=trusted-demo");
    commands = context.getBean(PaymentCommands.class);
    webhookCommands = context.getBean(PaymentWebhookCommands.class);
    queries = context.getBean(PaymentQueries.class);
    database =
        new PaymentDatabaseFixture(
            context.getBean(TransactionalJooqExecutor.class), fixture.postgres());
    stripe = context.getBean(PaymentWorkflowStripeFake.class);
    temporal = context.getBean(WorkflowClient.class);
  }

  @BeforeEach
  void resetFixture() throws Exception {
    reset();
  }

  @AfterEach
  void cleanFixture() throws Exception {
    reset();
  }

  @AfterAll
  void stopApplication() {
    if (context != null) context.close();
    fixture.close();
  }

  protected StartedPaymentRequest acceptAndStartPaymentRequest() throws Exception {
    var accepted = acceptPaymentRequest();
    var eventId = UUID.randomUUID();
    fixture.publishPaymentConsumerEvent(
        eventId, accepted.paymentRequestId(), null, "PaymentRequestAccepted");
    awaitPaymentConsumerEventStatus(eventId, PaymentConsumerEventStatus.ACCEPTED);
    awaitPaymentStatus(accepted.paymentRequestId(), PaymentStatus.AWAITING_CUSTOMER);
    var paymentId =
        queries.requestDetails(paymentOwner, accepted.paymentRequestId()).payment().paymentId();
    return new StartedPaymentRequest(accepted.paymentRequestId(), paymentId);
  }

  protected void cancelAndAwaitTerminal(StartedPaymentRequest payment) throws Exception {
    requestCancellation(payment.paymentRequestId());
    var eventId = UUID.randomUUID();
    fixture.publishPaymentConsumerEvent(
        eventId, payment.paymentRequestId(), payment.paymentId(), "PaymentCancellationRequested");
    awaitPaymentConsumerEventStatus(eventId, PaymentConsumerEventStatus.ACCEPTED);
    awaitPaymentStatus(payment.paymentRequestId(), PaymentStatus.CANCELLED);
    awaitWorkflowClosed(payment.paymentRequestId());
  }

  protected void requestCancellation(UUID requestId) {
    assertEquals(new CancelPaymentResult.Requested(), commands.cancel(paymentOwner, requestId));
  }

  protected PaymentRequestAcceptance acceptPaymentRequest() {
    var result =
        commands.submitRequest(
            new PaymentCommands.SubmitRequestSpec(
                paymentOwner, UUID.randomUUID(), UUID.randomUUID(), 100, "AUD"));
    var accepted =
        assertInstanceOf(SubmitPaymentRequestResult.Accepted.class, result).paymentRequest();
    paymentRequestIds.add(accepted.paymentRequestId());
    return accepted;
  }

  protected void recordSucceededStripeEvent(String stripeEventId, UUID paymentId, String intentId) {
    var webhook =
        PaymentWebhookTestSupport.paymentIntentSucceeded(stripeEventId, paymentId, intentId);
    assertEquals(
        WebhookAcceptance.ACCEPTED, webhookCommands.accept(webhook.body(), webhook.signature()));
  }

  protected void awaitPaymentConsumerEventStatus(UUID eventId, PaymentConsumerEventStatus status) {
    await(
        "payment consumer event %s to become %s".formatted(eventId, status),
        () -> paymentConsumerEventStatus(eventId) == status);
  }

  protected void awaitPaymentStatus(UUID requestId, PaymentStatus status) {
    await(
        "payment request %s to reach payment status %s".formatted(requestId, status),
        () -> paymentStatus(requestId) == status);
  }

  protected void awaitStripeEventApplied(String stripeEventId, String stripeStatus) {
    await(
        "Stripe event " + stripeEventId + " to be applied",
        () -> database.stripeEventApplied(stripeEventId, stripeStatus));
  }

  protected void awaitWorkflowClosed(UUID requestId) {
    await(
        "Temporal workflow for payment request " + requestId + " to close",
        () ->
            workflowStatus(requestId)
                == WorkflowExecutionStatus.WORKFLOW_EXECUTION_STATUS_COMPLETED);
  }

  protected WorkflowExecutionStatus workflowStatus(UUID requestId) {
    try {
      return temporal.newUntypedWorkflowStub(workflowId(requestId)).describe().getStatus();
    } catch (Exception unavailable) {
      return null;
    }
  }

  protected PaymentStatus paymentStatus(UUID requestId) {
    var details = queries.requestDetails(paymentOwner, requestId);
    return details == null || details.payment() == null ? null : details.payment().status();
  }

  protected String paymentIntentId(UUID requestId) {
    var details = queries.requestDetails(paymentOwner, requestId);
    return details == null || details.payment() == null
        ? null
        : details.payment().stripePaymentIntentId();
  }

  protected boolean hasAvailableSetup(UUID requestId) {
    var setup = queries.requestSetup(paymentOwner, requestId);
    return setup != null && setup.clientSecret() != null;
  }

  protected PaymentConsumerEventStatus paymentConsumerEventStatus(UUID eventId) {
    return database.consumerEventStatus(eventId);
  }

  protected int outboxCount(UUID paymentId, String eventType) {
    return database.outboxCount(paymentId, eventType);
  }

  protected int terminalOutboxCount(UUID paymentId) {
    return database.terminalOutboxCount(paymentId);
  }

  protected String stripeEventId() {
    return "evt_test_" + UUID.randomUUID();
  }

  protected void await(String description, BooleanSupplier condition) {
    var deadline = Instant.now().plus(WAIT_TIMEOUT);
    while (Instant.now().isBefore(deadline)) {
      if (condition.getAsBoolean()) return;
      try {
        Thread.sleep(POLL_INTERVAL);
      } catch (InterruptedException interrupted) {
        Thread.currentThread().interrupt();
        throw new IllegalStateException(interrupted);
      }
    }
    assertTrue(condition.getAsBoolean(), "Timed out waiting for " + description);
  }

  private void reset() throws Exception {
    terminateUnfinishedWorkflows();
    database.reset();
    stripe.reset();
  }

  private void terminateUnfinishedWorkflows() {
    for (var requestId : paymentRequestIds) {
      if (workflowStatus(requestId) == WorkflowExecutionStatus.WORKFLOW_EXECUTION_STATUS_RUNNING) {
        temporal.newUntypedWorkflowStub(workflowId(requestId)).terminate("test fixture cleanup");
        await(
            "Temporal workflow for payment request " + requestId + " to terminate",
            () ->
                workflowStatus(requestId)
                    != WorkflowExecutionStatus.WORKFLOW_EXECUTION_STATUS_RUNNING);
      }
    }
    paymentRequestIds.clear();
  }

  private static String workflowId(UUID requestId) {
    return "payment-request-" + requestId;
  }

  protected record StartedPaymentRequest(UUID paymentRequestId, UUID paymentId) {}
}
