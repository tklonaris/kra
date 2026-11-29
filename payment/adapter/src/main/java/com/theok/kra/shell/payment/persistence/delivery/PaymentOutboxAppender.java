package com.theok.kra.shell.payment.persistence.delivery;

import static com.theok.kra.shell.payment.generated.jooq.Tables.PAYMENT_OUTBOX;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.UUID;
import org.jooq.DSLContext;

/** Appends one request-scoped integration event through the transaction-bound DSL context. */
public final class PaymentOutboxAppender {
  private PaymentOutboxAppender() {}

  public static void append(
      DSLContext dsl,
      UUID paymentRequestId,
      UUID paymentId,
      PaymentEventType eventType,
      ObjectMapper objectMapper,
      String stripeEventId,
      UUID consumerEventId) {
    var payload =
        objectMapper
            .createObjectNode()
            .put("eventId", consumerEventId.toString())
            .put("paymentRequestId", paymentRequestId.toString())
            .put("eventType", eventType.eventName());
    if (paymentId != null) {
      payload.put("paymentId", paymentId.toString());
    }
    if (stripeEventId != null) {
      payload.put("stripeEventId", stripeEventId);
    }
    dsl.insertInto(PAYMENT_OUTBOX)
        .set(PAYMENT_OUTBOX.EVENT_ID, consumerEventId)
        .set(PAYMENT_OUTBOX.AGGREGATE_ID, paymentRequestId)
        .set(PAYMENT_OUTBOX.AGGREGATE_TYPE, "payment")
        .set(PAYMENT_OUTBOX.PAYMENT_REQUEST_ID, paymentRequestId)
        .set(PAYMENT_OUTBOX.PAYMENT_ID, paymentId)
        .set(PAYMENT_OUTBOX.EVENT_TYPE, eventType.eventName())
        .set(PAYMENT_OUTBOX.PROVIDER_EVENT_ID, stripeEventId)
        .set(PAYMENT_OUTBOX.PAYLOAD, payload)
        .execute();
  }

  public static void append(
      DSLContext dsl,
      UUID paymentRequestId,
      UUID paymentId,
      PaymentEventType eventType,
      ObjectMapper objectMapper) {
    append(dsl, paymentRequestId, paymentId, eventType, objectMapper, null, UUID.randomUUID());
  }

  public static void append(
      DSLContext dsl,
      UUID paymentRequestId,
      PaymentEventType eventType,
      ObjectMapper objectMapper) {
    append(dsl, paymentRequestId, null, eventType, objectMapper);
  }
}
