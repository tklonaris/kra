package com.theok.kra.shell.payment.persistence.delivery;

import static com.theok.kra.shell.payment.generated.jooq.Tables.PAYMENT;
import static com.theok.kra.shell.payment.generated.jooq.Tables.PAYMENT_CONSUMER_EVENT;
import static com.theok.kra.shell.payment.generated.jooq.Tables.PAYMENT_PROVIDER_EVENT;
import static java.util.Objects.requireNonNull;

import java.util.List;
import java.util.UUID;
import org.jooq.DSLContext;
import org.jooq.impl.DSL;

/** Transaction-scoped lookup of Stripe events associated with a payment and consumer receipt. */
public final class PaymentStripeEventAssociationLoader {
  private final DSLContext dsl;

  public PaymentStripeEventAssociationLoader(DSLContext dsl) {
    this.dsl = dsl;
  }

  public String findWebhookStripeEventId(UUID paymentId, UUID consumerId, String intentId) {
    return dsl.select(PAYMENT_PROVIDER_EVENT.PROVIDER_EVENT_ID)
        .from(PAYMENT_CONSUMER_EVENT)
        .join(PAYMENT_PROVIDER_EVENT)
        .on(PAYMENT_CONSUMER_EVENT.PROVIDER_EVENT_ID.eq(PAYMENT_PROVIDER_EVENT.PROVIDER_EVENT_ID))
        .where(PAYMENT_CONSUMER_EVENT.EVENT_ID.eq(consumerId))
        .and(PAYMENT_CONSUMER_EVENT.PAYMENT_ID.eq(paymentId))
        .and(PAYMENT_PROVIDER_EVENT.PAYMENT_ID.eq(paymentId))
        .and(PAYMENT_PROVIDER_EVENT.PROVIDER_PAYMENT_ID.eq(intentId))
        .fetchOne(PAYMENT_PROVIDER_EVENT.PROVIDER_EVENT_ID);
  }

  public String findWebhookStripePaymentIntentId(UUID paymentId, UUID consumerId) {
    return dsl.select(PAYMENT_PROVIDER_EVENT.PROVIDER_PAYMENT_ID)
        .from(PAYMENT_CONSUMER_EVENT)
        .join(PAYMENT_PROVIDER_EVENT)
        .on(PAYMENT_CONSUMER_EVENT.PROVIDER_EVENT_ID.eq(PAYMENT_PROVIDER_EVENT.PROVIDER_EVENT_ID))
        .where(PAYMENT_CONSUMER_EVENT.EVENT_ID.eq(consumerId))
        .and(PAYMENT_CONSUMER_EVENT.PAYMENT_ID.eq(paymentId))
        .and(PAYMENT_PROVIDER_EVENT.PAYMENT_ID.eq(paymentId))
        .fetchOne(PAYMENT_PROVIDER_EVENT.PROVIDER_PAYMENT_ID);
  }

  public UnappliedStripePaymentIntent loadUnappliedStripePaymentIntent(UUID paymentId) {
    return loadUnappliedStripePaymentIntent(paymentId, null);
  }

  public UnappliedStripePaymentIntent loadUnappliedStripePaymentIntent(
      UUID paymentId, String intentId) {
    var row =
        dsl.select(
                PAYMENT_PROVIDER_EVENT.PROVIDER_EVENT_ID,
                PAYMENT_PROVIDER_EVENT.PROVIDER_PAYMENT_ID)
            .from(PAYMENT_PROVIDER_EVENT)
            .where(PAYMENT_PROVIDER_EVENT.PAYMENT_ID.eq(paymentId))
            .and(PAYMENT_PROVIDER_EVENT.APPLIED_AT.isNull())
            .and(
                intentId == null
                    ? DSL.trueCondition()
                    : PAYMENT_PROVIDER_EVENT.PROVIDER_PAYMENT_ID.eq(intentId))
            .orderBy(PAYMENT_PROVIDER_EVENT.RECEIVED_AT.asc())
            .fetchAny();
    return row == null
        ? null
        : new UnappliedStripePaymentIntent(
            requireNonNull(row.get(PAYMENT_PROVIDER_EVENT.PROVIDER_EVENT_ID)),
            requireNonNull(row.get(PAYMENT_PROVIDER_EVENT.PROVIDER_PAYMENT_ID)));
  }

  public List<String> loadUnappliedStripeEventIds(UUID paymentId) {
    return dsl.select(PAYMENT_PROVIDER_EVENT.PROVIDER_EVENT_ID)
        .from(PAYMENT_PROVIDER_EVENT)
        .join(PAYMENT)
        .on(PAYMENT_PROVIDER_EVENT.PAYMENT_ID.eq(PAYMENT.ID))
        .where(PAYMENT_PROVIDER_EVENT.PAYMENT_ID.eq(paymentId))
        .and(PAYMENT_PROVIDER_EVENT.APPLIED_AT.isNull())
        .and(
            PAYMENT
                .PROVIDER_PAYMENT_ID
                .isNull()
                .or(PAYMENT_PROVIDER_EVENT.PROVIDER_PAYMENT_ID.eq(PAYMENT.PROVIDER_PAYMENT_ID)))
        .fetch(PAYMENT_PROVIDER_EVENT.PROVIDER_EVENT_ID);
  }
}
