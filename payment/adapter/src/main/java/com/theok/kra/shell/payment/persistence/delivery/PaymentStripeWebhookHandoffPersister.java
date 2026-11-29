package com.theok.kra.shell.payment.persistence.delivery;

import static com.theok.kra.shell.payment.generated.jooq.Tables.PAYMENT_CONSUMER_EVENT;
import static com.theok.kra.shell.payment.generated.jooq.Tables.PAYMENT_WEBHOOK_HANDOFF;
import static java.util.Objects.requireNonNull;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.UUID;
import org.jooq.DSLContext;

/** Transaction-scoped saga wake-up for a verified Stripe webhook event. */
public final class PaymentStripeWebhookHandoffPersister {
  private final DSLContext dsl;
  private final ObjectMapper objectMapper;

  public PaymentStripeWebhookHandoffPersister(DSLContext dsl, ObjectMapper objectMapper) {
    this.dsl = dsl;
    this.objectMapper = objectMapper;
  }

  public void append(UUID requestId, UUID paymentId, String stripeEventId) {
    var nextId = UUID.randomUUID();
    UUID eventId = null;
    if (dsl.insertInto(PAYMENT_WEBHOOK_HANDOFF)
            .set(PAYMENT_WEBHOOK_HANDOFF.PAYMENT_ID, paymentId)
            .set(PAYMENT_WEBHOOK_HANDOFF.PROVIDER_EVENT_ID, stripeEventId)
            .set(PAYMENT_WEBHOOK_HANDOFF.OUTBOX_EVENT_ID, nextId)
            .onConflict(
                PAYMENT_WEBHOOK_HANDOFF.PAYMENT_ID, PAYMENT_WEBHOOK_HANDOFF.PROVIDER_EVENT_ID)
            .doNothing()
            .execute()
        == 1) {
      eventId = nextId;
    } else {
      var priorId =
          requireNonNull(
              dsl.select(PAYMENT_WEBHOOK_HANDOFF.OUTBOX_EVENT_ID)
                  .from(PAYMENT_WEBHOOK_HANDOFF)
                  .where(PAYMENT_WEBHOOK_HANDOFF.PAYMENT_ID.eq(paymentId))
                  .and(PAYMENT_WEBHOOK_HANDOFF.PROVIDER_EVENT_ID.eq(stripeEventId))
                  .forUpdate()
                  .fetchOne(PAYMENT_WEBHOOK_HANDOFF.OUTBOX_EVENT_ID));
      var status =
          dsl.select(PAYMENT_CONSUMER_EVENT.DELIVERY_STATUS)
              .from(PAYMENT_CONSUMER_EVENT)
              .where(PAYMENT_CONSUMER_EVENT.EVENT_ID.eq(priorId))
              .fetchOne(PAYMENT_CONSUMER_EVENT.DELIVERY_STATUS);
      if (status != null
          && !status.equals(PaymentConsumerEventStatus.PENDING.name())
          && dsl.update(PAYMENT_WEBHOOK_HANDOFF)
                  .set(PAYMENT_WEBHOOK_HANDOFF.OUTBOX_EVENT_ID, nextId)
                  .where(PAYMENT_WEBHOOK_HANDOFF.PAYMENT_ID.eq(paymentId))
                  .and(PAYMENT_WEBHOOK_HANDOFF.PROVIDER_EVENT_ID.eq(stripeEventId))
                  .and(PAYMENT_WEBHOOK_HANDOFF.OUTBOX_EVENT_ID.eq(priorId))
                  .execute()
              == 1) {
        eventId = nextId;
      }
    }
    if (eventId != null) {
      PaymentOutboxAppender.append(
          dsl,
          requestId,
          paymentId,
          PaymentEventType.WEBHOOK_RECEIVED,
          objectMapper,
          stripeEventId,
          eventId);
    }
  }
}
