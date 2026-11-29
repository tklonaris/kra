package com.theok.kra.core.payment.domain;

import static java.util.Objects.requireNonNull;

public sealed interface PaymentStatusDecision
    permits PaymentStatusDecision.Change,
        PaymentStatusDecision.NoChange,
        PaymentStatusDecision.ConflictingTerminalOutcome {
  record Change(PaymentStatusChange statusChange) implements PaymentStatusDecision {
    public Change {
      requireNonNull(statusChange, "statusChange");
    }
  }

  record NoChange() implements PaymentStatusDecision {}

  record ConflictingTerminalOutcome(PaymentStatus persistedStatus, PaymentStatus requestedStatus)
      implements PaymentStatusDecision {
    public ConflictingTerminalOutcome {
      requireNonNull(persistedStatus, "persistedStatus");
      requireNonNull(requestedStatus, "requestedStatus");
    }
  }
}
