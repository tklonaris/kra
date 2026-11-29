package com.theok.kra.shell.payment.workflow.operations;

import java.util.UUID;

public final class RetryablePaymentTransitionConflict extends RuntimeException {
  public RetryablePaymentTransitionConflict(UUID paymentId) {
    super("Payment " + paymentId + " changed during status update");
  }
}
