package com.theok.kra.shell.payment.workflow.operations.lifecycle;

import java.util.UUID;

/** Signals that verified provider state could not be durably applied. */
public final class PaymentProviderStatePersistenceFailure extends RuntimeException {
  public PaymentProviderStatePersistenceFailure(UUID paymentId, Throwable cause) {
    super("Provider state could not be persisted for payment " + paymentId, cause);
  }
}
