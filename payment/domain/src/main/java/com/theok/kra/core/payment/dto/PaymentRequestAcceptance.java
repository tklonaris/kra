package com.theok.kra.core.payment.dto;

import static java.util.Objects.requireNonNull;

import com.theok.kra.core.payment.domain.PaymentRequestStatus;
import java.time.Instant;
import java.util.UUID;

/** Immutable outcome recorded when a payment request is first accepted. */
public record PaymentRequestAcceptance(
    UUID paymentRequestId,
    UUID purchaseReference,
    long amountMinor,
    String currency,
    PaymentRequestStatus status,
    Instant checkoutDeadlineAt) {
  public PaymentRequestAcceptance {
    requireNonNull(paymentRequestId, "paymentRequestId");
    requireNonNull(purchaseReference, "purchaseReference");
    requireNonNull(currency, "currency");
    requireNonNull(checkoutDeadlineAt, "checkoutDeadlineAt");
    if (status != PaymentRequestStatus.ACCEPTED) {
      throw new IllegalArgumentException(
          "A payment request acceptance must record the accepted initial status");
    }
  }
}
