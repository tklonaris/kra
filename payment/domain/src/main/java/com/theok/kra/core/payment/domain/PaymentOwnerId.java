package com.theok.kra.core.payment.domain;

/** Opaque, immutable identity that owns a payment and scopes customer access. */
public record PaymentOwnerId(String value) {
  private static final int MAX_LENGTH = 512;

  public PaymentOwnerId {
    if (value == null || value.isBlank()) {
      throw new IllegalArgumentException("Payment owner ID must not be blank");
    }
    if (value.length() > MAX_LENGTH) {
      throw new IllegalArgumentException(
          "Payment owner ID must not exceed " + MAX_LENGTH + " characters");
    }
  }
}
