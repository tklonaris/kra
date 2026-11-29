package com.theok.kra.shell.payment.workflow.stripe;

import com.theok.kra.core.payment.domain.TerminalReason;

/** Returns a locally claimed cancellation cause only when Stripe corroborates that cause. */
public final class StripeCancellationReason {
  private StripeCancellationReason() {}

  public static TerminalReason corroboratedLocalCancellationReason(
      TerminalReason claimedReason, String stripeReason) {
    if (claimedReason == null) return null;
    return switch (claimedReason) {
      case CUSTOMER_CANCELLED ->
          "requested_by_customer".equals(stripeReason) ? claimedReason : null;
      case CHECKOUT_EXPIRED -> "abandoned".equals(stripeReason) ? claimedReason : null;
      default -> null;
    };
  }
}
