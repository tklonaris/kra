package com.theok.kra.core.payment.domain;

import java.time.Instant;

/** Pure setup-read policy; query projections supply the payment facts directly. */
public final class PaymentRequestSetupStatuses {
  private PaymentRequestSetupStatuses() {}

  public static PaymentRequestSetupStatus resolve(
      PaymentStatus status, Instant checkoutDeadlineAt, Instant now) {
    if (status.terminal()) {
      return PaymentRequestSetupStatus.UNAVAILABLE;
    }
    if (!now.isBefore(checkoutDeadlineAt)) {
      return PaymentRequestSetupStatus.EXPIRED;
    }
    return status == PaymentStatus.AWAITING_CUSTOMER
        ? PaymentRequestSetupStatus.AVAILABLE
        : PaymentRequestSetupStatus.PENDING;
  }
}
