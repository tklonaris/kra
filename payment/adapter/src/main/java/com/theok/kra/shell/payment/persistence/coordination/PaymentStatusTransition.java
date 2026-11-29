package com.theok.kra.shell.payment.persistence.coordination;

import com.theok.kra.core.payment.domain.PaymentStatus;

public sealed interface PaymentStatusTransition
    permits PaymentStatusTransition.Updated,
        PaymentStatusTransition.MatchingTerminalOutcome,
        PaymentStatusTransition.ConflictingTerminalOutcome,
        PaymentStatusTransition.RefreshRequired {
  record Updated() implements PaymentStatusTransition {}

  record MatchingTerminalOutcome() implements PaymentStatusTransition {}

  record ConflictingTerminalOutcome(PaymentStatus persistedStatus, PaymentStatus requestedStatus)
      implements PaymentStatusTransition {}

  record RefreshRequired(PaymentStatus persistedStatus) implements PaymentStatusTransition {}
}
