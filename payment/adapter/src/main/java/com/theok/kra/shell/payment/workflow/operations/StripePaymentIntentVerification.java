package com.theok.kra.shell.payment.workflow.operations;

import static java.util.Objects.requireNonNull;

import com.stripe.model.PaymentIntent;
import com.theok.kra.shell.payment.persistence.coordination.PaymentWorkflowState;

/** Verifies Stripe facts against the durable payment identity and commercial terms. */
public final class StripePaymentIntentVerification {
  private StripePaymentIntentVerification() {}

  public static boolean matchesCommercialTerms(PaymentIntent intent, PaymentWorkflowState payment) {
    return payment.amountMinor() == intent.getAmount()
        && payment.currency().equalsIgnoreCase(intent.getCurrency())
        && payment.paymentId().toString().equals(intent.getMetadata().get("kra_payment_id"));
  }

  public static boolean matchesKnownPayment(
      PaymentIntent intent, String expectedIntentId, PaymentWorkflowState payment) {
    return expectedIntentId.equals(intent.getId()) && matchesCommercialTerms(intent, payment);
  }

  public static String requireCreatedIntentId(PaymentIntent intent, PaymentWorkflowState payment) {
    var id = requireNonNull(intent.getId(), "Stripe create response has no payment intent ID");
    if (id.isBlank())
      throw new IllegalStateException("Stripe create response has a blank payment intent ID");
    if (!matchesCommercialTerms(intent, payment)) {
      throw new IllegalStateException(
          "Stripe create response does not match payment " + payment.paymentId());
    }
    return id;
  }
}
