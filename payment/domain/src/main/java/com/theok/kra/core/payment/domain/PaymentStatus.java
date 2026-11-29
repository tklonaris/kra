package com.theok.kra.core.payment.domain;

import java.util.Set;

public enum PaymentStatus {
  REQUESTED,
  AWAITING_CUSTOMER,
  PROCESSING,
  SUCCEEDED(true),
  CANCELLED(true);

  private static final Set<PaymentStatus> TERMINAL_STATUSES = Set.of(SUCCEEDED, CANCELLED);

  private final boolean terminal;

  PaymentStatus() {
    this(false);
  }

  PaymentStatus(boolean terminal) {
    this.terminal = terminal;
  }

  public boolean terminal() {
    return terminal;
  }

  public boolean checkoutExpiryApplies() {
    return this == REQUESTED || this == AWAITING_CUSTOMER;
  }

  public static Set<PaymentStatus> terminalStatuses() {
    return TERMINAL_STATUSES;
  }
}
