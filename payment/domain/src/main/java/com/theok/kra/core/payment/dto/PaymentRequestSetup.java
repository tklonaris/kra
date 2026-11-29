package com.theok.kra.core.payment.dto;

import static java.util.Objects.requireNonNull;

import com.theok.kra.core.payment.domain.PaymentRequestSetupStatus;

public record PaymentRequestSetup(PaymentRequestSetupStatus status, String clientSecret) {
  public PaymentRequestSetup {
    requireNonNull(status, "status");
    if ((status == PaymentRequestSetupStatus.AVAILABLE) != (clientSecret != null)) {
      throw new IllegalArgumentException(
          "Only an available payment setup may contain a client secret");
    }
  }

  public PaymentRequestSetup(PaymentRequestSetupStatus status) {
    this(status, null);
  }

  @Override
  public String toString() {
    return "PaymentRequestSetup[status=" + status + ", clientSecret=<redacted>]";
  }
}
