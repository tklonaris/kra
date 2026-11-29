package com.theok.kra.shell.payment.workflow.operations.lifecycle;

import com.theok.kra.core.payment.domain.PaymentStatus;

public sealed interface StatusUpdateApplyResult
    permits StatusUpdateApplyResult.Applied,
        StatusUpdateApplyResult.RefreshRequired,
        StatusUpdateApplyResult.ConflictingTerminalOutcome {
  record Applied() implements StatusUpdateApplyResult {}

  record RefreshRequired() implements StatusUpdateApplyResult {}

  record ConflictingTerminalOutcome(PaymentStatus persistedStatus, PaymentStatus requestedStatus)
      implements StatusUpdateApplyResult {}
}
