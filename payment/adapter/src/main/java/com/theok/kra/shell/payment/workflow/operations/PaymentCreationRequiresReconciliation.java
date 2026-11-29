package com.theok.kra.shell.payment.workflow.operations;

import java.util.UUID;

public final class PaymentCreationRequiresReconciliation extends RuntimeException {
  public PaymentCreationRequiresReconciliation(UUID paymentId) {
    this(paymentId, null);
  }

  public PaymentCreationRequiresReconciliation(UUID paymentId, Throwable cause) {
    super("Payment " + paymentId + " requires Stripe creation reconciliation", cause);
  }
}
