package com.theok.kra.shell.payment.persistence.delivery;

public record UnappliedStripePaymentIntent(String stripeEventId, String stripePaymentIntentId) {}
