package com.theok.kra.core.payment.domain;

/** Provider-neutral payment status facts supplied by the imperative Stripe adapter. */
public enum PaymentStatusUpdate {
  AWAITING_CUSTOMER,
  PROCESSING,
  SUCCEEDED,
  CANCELLED
}
