package com.theok.kra.shell.payment.persistence.delivery;

import java.util.UUID;

/** Verified Stripe webhook fact awaiting durable payment association. */
public record PaymentStripeEvent(
    String stripeEventId,
    String stripePaymentIntentId,
    String eventType,
    long amountMinor,
    String currency,
    UUID candidatePaymentId) {}
