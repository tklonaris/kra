package com.theok.kra.core.payment.dto;

import static java.util.Objects.requireNonNull;

import com.theok.kra.core.payment.domain.PaymentRequestStatus;
import java.time.Instant;
import java.util.UUID;

public record PaymentRequestSnapshot(
    UUID paymentRequestId,
    UUID purchaseReference,
    long amountMinor,
    String currency,
    PaymentRequestStatus status,
    Instant checkoutDeadlineAt,
    Instant processingDeadlineAt,
    PaymentSnapshot payment) {
  public PaymentRequestSnapshot {
    requireNonNull(paymentRequestId, "paymentRequestId");
    requireNonNull(purchaseReference, "purchaseReference");
    requireNonNull(currency, "currency");
    requireNonNull(status, "status");
    requireNonNull(checkoutDeadlineAt, "checkoutDeadlineAt");
    requireNonNull(processingDeadlineAt, "processingDeadlineAt");
  }
}
