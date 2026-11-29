package com.theok.kra.core.payment.domain;

public enum TerminalReason {
  PROVIDER_CANCELLED,
  CHECKOUT_EXPIRED,
  CUSTOMER_CANCELLED,
  CAUSE_UNDETERMINED;

  public boolean isLocalCancellation() {
    return this == CHECKOUT_EXPIRED || this == CUSTOMER_CANCELLED;
  }

  public boolean resolvesUndeterminedCancellation() {
    return this != CAUSE_UNDETERMINED;
  }
}
