package com.theok.kra.core.payment.domain;

import static java.util.Objects.requireNonNull;

/** A pure, domain-issued expected-state transition for persistence to apply atomically. */
public sealed interface PaymentStatusChange permits ExpectedPaymentStatusChange {
  PaymentStatus expectedStatus();

  PaymentStatus nextStatus();
}

record ExpectedPaymentStatusChange(PaymentStatus expectedStatus, PaymentStatus nextStatus)
    implements PaymentStatusChange {
  ExpectedPaymentStatusChange {
    requireNonNull(expectedStatus, "expectedStatus");
    requireNonNull(nextStatus, "nextStatus");
  }
}
