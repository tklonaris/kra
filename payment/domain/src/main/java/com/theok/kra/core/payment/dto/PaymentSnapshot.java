package com.theok.kra.core.payment.dto;

import static java.util.Objects.requireNonNull;

import com.theok.kra.core.payment.domain.PaymentStatus;
import com.theok.kra.core.payment.domain.TerminalReason;
import java.util.UUID;

public record PaymentSnapshot(
    UUID paymentId,
    PaymentStatus status,
    String stripePaymentIntentId,
    TerminalReason terminalReason,
    boolean reconciliationRequired) {
  public PaymentSnapshot {
    requireNonNull(paymentId, "paymentId");
    requireNonNull(status, "status");
  }
}
