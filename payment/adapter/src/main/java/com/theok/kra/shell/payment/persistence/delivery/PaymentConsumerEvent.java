package com.theok.kra.shell.payment.persistence.delivery;

import java.util.UUID;

public record PaymentConsumerEvent(
    UUID consumerEventId,
    UUID paymentRequestId,
    UUID paymentId,
    PaymentEventType eventType,
    String stripeEventId) {
  public PaymentConsumerEvent(
      UUID consumerEventId, UUID paymentRequestId, UUID paymentId, PaymentEventType eventType) {
    this(consumerEventId, paymentRequestId, paymentId, eventType, null);
  }
}
