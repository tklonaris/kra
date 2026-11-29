package com.theok.kra.shell.payment.persistence.delivery;

import static com.theok.kra.shell.payment.generated.jooq.Tables.PAYMENT_PROVIDER_EVENT;

import java.util.UUID;
import org.jooq.DSLContext;
import org.jooq.impl.DSL;

/** Transaction-scoped persistence of a Stripe event applied to durable payment state. */
public final class PaymentStripeEventApplicationPersister {
  private final DSLContext dsl;

  public PaymentStripeEventApplicationPersister(DSLContext dsl) {
    this.dsl = dsl;
  }

  public void markApplied(
      String eventId,
      UUID paymentId,
      String intentId,
      String stripeStatus,
      String cancellationReason) {
    var updated =
        dsl.update(PAYMENT_PROVIDER_EVENT)
            .set(PAYMENT_PROVIDER_EVENT.APPLIED_AT, DSL.currentOffsetDateTime())
            .set(PAYMENT_PROVIDER_EVENT.PROVIDER_STATUS, stripeStatus)
            .set(PAYMENT_PROVIDER_EVENT.PROVIDER_CANCELLATION_REASON, cancellationReason)
            .where(PAYMENT_PROVIDER_EVENT.PROVIDER_EVENT_ID.eq(eventId))
            .and(PAYMENT_PROVIDER_EVENT.PAYMENT_ID.eq(paymentId))
            .and(PAYMENT_PROVIDER_EVENT.PROVIDER_PAYMENT_ID.eq(intentId))
            .execute();
    if (updated != 1)
      throw new IllegalStateException(
          "Stripe event must belong to the payment being marked applied");
  }
}
