package com.theok.kra.app.payment;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import com.theok.kra.app.testsupport.payment.PaymentWorkflowPersistenceTestSupport;
import com.theok.kra.shell.payment.persistence.delivery.PaymentConsumerEvent;
import com.theok.kra.shell.payment.persistence.delivery.PaymentConsumerEventStatus;
import com.theok.kra.shell.payment.persistence.delivery.PaymentEventType;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;

/** Verifies idempotent, durable RabbitMQ consumer receipts. */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class PaymentConsumerEventIntegrationTest extends PaymentWorkflowPersistenceTestSupport {
  @Test
  void duplicateBrokerDeliveryKeepsRecordedAcceptedOutcome() {
    var event = requestAcceptedEvent(acceptPaymentRequest().paymentRequestId());
    assertEquals(PaymentConsumerEventStatus.PENDING, fixture.eventPersister().receive(event));
    fixture.eventPersister().accepted(event.consumerEventId());
    assertEquals(PaymentConsumerEventStatus.ACCEPTED, fixture.eventPersister().receive(event));
  }

  @Test
  void staleCompletionCannotOverwriteRequestedDeadLetter() {
    var event = requestAcceptedEvent(acceptPaymentRequest().paymentRequestId());
    assertEquals(PaymentConsumerEventStatus.PENDING, fixture.eventPersister().receive(event));
    fixture.eventPersister().requestDlq(event.consumerEventId(), "workflow dispatch failed");
    fixture.eventPersister().accepted(event.consumerEventId());
    assertEquals(PaymentConsumerEventStatus.DLQ_REQUESTED, fixture.eventPersister().receive(event));
  }

  @Test
  void duplicateConsumerEventIdRejectsIncompatiblePayload() {
    var event = requestAcceptedEvent(acceptPaymentRequest().paymentRequestId());
    assertEquals(PaymentConsumerEventStatus.PENDING, fixture.eventPersister().receive(event));
    var incompatible =
        new PaymentConsumerEvent(
            event.consumerEventId(),
            event.paymentRequestId(),
            event.paymentId(),
            PaymentEventType.RETRY_REQUESTED,
            event.stripeEventId());
    assertThrows(IllegalStateException.class, () -> fixture.eventPersister().receive(incompatible));
  }

  private static PaymentConsumerEvent requestAcceptedEvent(UUID requestId) {
    return new PaymentConsumerEvent(
        UUID.randomUUID(), requestId, null, PaymentEventType.REQUEST_ACCEPTED, null);
  }
}
