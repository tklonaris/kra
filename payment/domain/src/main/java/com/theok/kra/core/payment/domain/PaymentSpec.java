package com.theok.kra.core.payment.domain;

import java.util.UUID;

/** Immutable commercial terms accepted with a payment request. */
public record PaymentSpec(UUID purchaseReference, long amountMinor, String currency) {
  public PaymentSpec {
    if (purchaseReference == null) {
      throw new IllegalArgumentException("Purchase reference is required");
    }
    if (amountMinor <= 0) {
      throw new IllegalArgumentException("Payment amount must be positive");
    }
    if (!"AUD".equals(currency)) {
      throw new IllegalArgumentException("Only AUD is supported");
    }
  }
}
