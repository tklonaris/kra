package com.theok.kra.shell.payment.persistence.request;

/** An idempotency key or commercial purchase reference was reused with incompatible input. */
public final class PaymentRequestPersistenceConflict extends RuntimeException {
  public PaymentRequestPersistenceConflict() {
    super(null, null, false, false);
  }
}
