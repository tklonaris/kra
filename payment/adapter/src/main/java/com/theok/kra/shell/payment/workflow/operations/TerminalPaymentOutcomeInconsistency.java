package com.theok.kra.shell.payment.workflow.operations;

import com.theok.kra.core.payment.domain.PaymentStatus;

/** A verified provider terminal fact contradicts the durable terminal payment outcome. */
public final class TerminalPaymentOutcomeInconsistency extends RuntimeException {
  public static final String FAILURE_TYPE = "terminal-payment-outcome-inconsistency";

  public TerminalPaymentOutcomeInconsistency(PaymentStatus persisted, PaymentStatus requested) {
    super(
        "Conflicting terminal payment outcome: persisted=%s requested=%s"
            .formatted(persisted, requested));
  }
}
