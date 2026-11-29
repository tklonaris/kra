package com.theok.kra.shell.payment.persistence.coordination;

import com.theok.kra.core.payment.domain.TerminalReason;

/** A durable cancellation decision; broker events merely prompt this decision to be evaluated. */
public sealed interface PaymentCancellationDecision
    permits PaymentCancellationDecision.NoAction,
        PaymentCancellationDecision.FinalizeWithoutProviderIntent,
        PaymentCancellationDecision.ReconcileUnrecordedProviderIntent,
        PaymentCancellationDecision.ReconcileTerminalProviderState,
        PaymentCancellationDecision.ReconcileProviderIntent {
  record NoAction(PaymentWorkflowState payment) implements PaymentCancellationDecision {}

  record FinalizeWithoutProviderIntent(PaymentWorkflowState payment, TerminalReason reason)
      implements PaymentCancellationDecision {}

  /** A provider create may have succeeded but its intent ID is not durably known yet. */
  record ReconcileUnrecordedProviderIntent(PaymentWorkflowState payment, TerminalReason reason)
      implements PaymentCancellationDecision {}

  /** A terminal cancellation must still verify its previously undetermined provider cause. */
  record ReconcileTerminalProviderState(PaymentWorkflowState payment)
      implements PaymentCancellationDecision {}

  record ReconcileProviderIntent(PaymentWorkflowState payment, TerminalReason reason)
      implements PaymentCancellationDecision {}
}
