package com.theok.kra.app.payment;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.stripe.param.PaymentIntentCancelParams;
import com.theok.kra.app.testsupport.payment.PaymentWorkflowRuntimeIntegrationTestSupport;
import com.theok.kra.core.payment.domain.PaymentStatus;
import com.theok.kra.shell.payment.persistence.delivery.PaymentConsumerEventStatus;
import io.temporal.api.enums.v1.WorkflowExecutionStatus;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;

/** Exercises the real PostgreSQL, RabbitMQ, and Temporal worker path. */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class PaymentWorkflowBrokerIntegrationTest extends PaymentWorkflowRuntimeIntegrationTestSupport {
  @Test
  void brokerCreatesOneDurableStripeIntentAndEncryptsClientSecret() throws Exception {
    var payment = acceptAndStartPaymentRequest();
    await(
        "payment intent and encrypted client secret to be persisted",
        () ->
            paymentIntentId(payment.paymentRequestId()) != null
                && hasAvailableSetup(payment.paymentRequestId()));
    assertEquals(1, stripe.createCount());
    assertNotNull(paymentIntentId(payment.paymentRequestId()));
    assertTrue(hasAvailableSetup(payment.paymentRequestId()));
    cancelAndAwaitTerminal(payment);
  }

  @Test
  void brokerCancellationCancelsStripeAndPublishesOneTerminalEvent() throws Exception {
    var payment = acceptAndStartPaymentRequest();
    var intentId = paymentIntentId(payment.paymentRequestId());
    var cancellationEventId = UUID.randomUUID();
    requestCancellation(payment.paymentRequestId());
    fixture.publishPaymentConsumerEvent(
        cancellationEventId,
        payment.paymentRequestId(),
        payment.paymentId(),
        "PaymentCancellationRequested");
    awaitPaymentConsumerEventStatus(cancellationEventId, PaymentConsumerEventStatus.ACCEPTED);
    awaitPaymentStatus(payment.paymentRequestId(), PaymentStatus.CANCELLED);
    awaitWorkflowClosed(payment.paymentRequestId());
    assertEquals(1, stripe.cancellationCount());
    var cancellation = stripe.cancellationRequest(intentId);
    assertNotNull(cancellation);
    assertEquals(
        "kra-payment-cancel-" + payment.paymentId() + "-customer_cancelled",
        cancellation.idempotencyKey());
    assertEquals(
        PaymentIntentCancelParams.CancellationReason.REQUESTED_BY_CUSTOMER, cancellation.reason());
    assertEquals(1, terminalOutboxCount(payment.paymentId()));
    assertEquals(1, outboxCount(payment.paymentId(), "PaymentCancelled"));
  }

  @Test
  void webhookCompletionPersistsProviderFactAndTerminalOutcome() throws Exception {
    var payment = acceptAndStartPaymentRequest();
    var intentId = paymentIntentId(payment.paymentRequestId());
    var stripeEventId = stripeEventId();
    var webhookEventId = UUID.randomUUID();
    stripe.markSucceeded(intentId);
    recordSucceededStripeEvent(stripeEventId, payment.paymentId(), intentId);
    fixture.publishPaymentConsumerEvent(
        webhookEventId,
        payment.paymentRequestId(),
        payment.paymentId(),
        "PaymentWebhookReceived",
        stripeEventId);
    awaitPaymentConsumerEventStatus(webhookEventId, PaymentConsumerEventStatus.ACCEPTED);
    awaitPaymentStatus(payment.paymentRequestId(), PaymentStatus.SUCCEEDED);
    awaitStripeEventApplied(stripeEventId, "succeeded");
    awaitWorkflowClosed(payment.paymentRequestId());
    assertEquals(1, terminalOutboxCount(payment.paymentId()));
    assertEquals(1, outboxCount(payment.paymentId(), "PaymentSucceeded"));
  }

  @Test
  void lateCancellationReentersCompletedSagaWithoutAnotherProviderCancellation() throws Exception {
    var payment = acceptAndStartPaymentRequest();
    cancelAndAwaitTerminal(payment);
    var delayedEventId = UUID.randomUUID();
    fixture.publishPaymentConsumerEvent(
        delayedEventId,
        payment.paymentRequestId(),
        payment.paymentId(),
        "PaymentCancellationRequested");
    awaitPaymentConsumerEventStatus(delayedEventId, PaymentConsumerEventStatus.ACCEPTED);
    assertEquals(1, stripe.cancellationCount());
    assertEquals(
        WorkflowExecutionStatus.WORKFLOW_EXECUTION_STATUS_COMPLETED,
        workflowStatus(payment.paymentRequestId()));
  }

  @Test
  void terminalNotificationsAreSkippedWithoutStartingSaga() throws Exception {
    var request = acceptPaymentRequest();
    var terminalNotificationId = UUID.randomUUID();
    fixture.publishPaymentConsumerEvent(
        terminalNotificationId, request.paymentRequestId(), null, "PaymentSucceeded");
    awaitPaymentConsumerEventStatus(terminalNotificationId, PaymentConsumerEventStatus.SKIPPED);
    assertNull(workflowStatus(request.paymentRequestId()));
    assertNull(paymentStatus(request.paymentRequestId()));
    assertEquals(0, stripe.createCount());
  }

  @Test
  void completedWorkflowReentersForConfirmingProviderEvent() throws Exception {
    var payment = acceptAndStartPaymentRequest();
    var intentId = paymentIntentId(payment.paymentRequestId());
    var firstStripeEventId = stripeEventId();
    stripe.markSucceeded(intentId);
    recordSucceededStripeEvent(firstStripeEventId, payment.paymentId(), intentId);
    var completionEventId = UUID.randomUUID();
    fixture.publishPaymentConsumerEvent(
        completionEventId,
        payment.paymentRequestId(),
        payment.paymentId(),
        "PaymentWebhookReceived",
        firstStripeEventId);
    awaitPaymentConsumerEventStatus(completionEventId, PaymentConsumerEventStatus.ACCEPTED);
    awaitPaymentStatus(payment.paymentRequestId(), PaymentStatus.SUCCEEDED);
    awaitWorkflowClosed(payment.paymentRequestId());

    var confirmingStripeEventId = stripeEventId();
    var recoveryEventId = UUID.randomUUID();
    recordSucceededStripeEvent(confirmingStripeEventId, payment.paymentId(), intentId);
    fixture.publishPaymentConsumerEvent(
        recoveryEventId,
        payment.paymentRequestId(),
        payment.paymentId(),
        "PaymentWebhookReceived",
        confirmingStripeEventId);
    awaitPaymentConsumerEventStatus(recoveryEventId, PaymentConsumerEventStatus.ACCEPTED);
    awaitStripeEventApplied(confirmingStripeEventId, "succeeded");
    assertEquals(PaymentStatus.SUCCEEDED, paymentStatus(payment.paymentRequestId()));
    assertEquals(1, terminalOutboxCount(payment.paymentId()));
    assertEquals(1, stripe.createCount());
    assertEquals(
        WorkflowExecutionStatus.WORKFLOW_EXECUTION_STATUS_COMPLETED,
        workflowStatus(payment.paymentRequestId()));
  }

  @Test
  void duplicateDeliveryAndWorkflowStartAreAccepted() throws Exception {
    var payment = acceptAndStartPaymentRequest();
    var duplicateDeliveryId = UUID.randomUUID();
    fixture.publishPaymentConsumerEvent(
        duplicateDeliveryId, payment.paymentRequestId(), null, "PaymentRequestAccepted");
    awaitPaymentConsumerEventStatus(duplicateDeliveryId, PaymentConsumerEventStatus.ACCEPTED);
    awaitPaymentStatus(payment.paymentRequestId(), PaymentStatus.AWAITING_CUSTOMER);
    fixture.publishPaymentConsumerEvent(
        duplicateDeliveryId, payment.paymentRequestId(), null, "PaymentRequestAccepted");
    awaitPaymentConsumerEventStatus(duplicateDeliveryId, PaymentConsumerEventStatus.ACCEPTED);
    var duplicateWorkflowStartId = UUID.randomUUID();
    fixture.publishPaymentConsumerEvent(
        duplicateWorkflowStartId, payment.paymentRequestId(), null, "PaymentRequestAccepted");
    awaitPaymentConsumerEventStatus(duplicateWorkflowStartId, PaymentConsumerEventStatus.ACCEPTED);
    assertEquals(1, stripe.createCount());
    assertEquals(
        PaymentConsumerEventStatus.ACCEPTED, paymentConsumerEventStatus(duplicateDeliveryId));
    assertEquals(
        PaymentConsumerEventStatus.ACCEPTED, paymentConsumerEventStatus(duplicateWorkflowStartId));
    cancelAndAwaitTerminal(payment);
  }
}
