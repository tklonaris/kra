package com.theok.kra.shell.payment.workflow.operations.lifecycle;

import static com.theok.kra.shell.payment.workflow.stripe.StripeCancellationReason.corroboratedLocalCancellationReason;
import static java.util.Objects.requireNonNull;

import com.theok.kra.core.payment.domain.IntentCreationState;
import com.theok.kra.core.payment.domain.PaymentStatus;
import com.theok.kra.core.payment.domain.PaymentStatusDecision;
import com.theok.kra.core.payment.domain.PaymentStatusTransitions;
import com.theok.kra.core.payment.domain.PaymentStatusUpdate;
import com.theok.kra.core.payment.domain.TerminalReason;
import com.theok.kra.shell.payment.persistence.coordination.PaymentStatusTransition;
import com.theok.kra.shell.payment.persistence.coordination.PaymentWorkflowPersistence;
import com.theok.kra.shell.payment.persistence.coordination.PaymentWorkflowPersister;
import com.theok.kra.shell.payment.persistence.coordination.PaymentWorkflowState;
import java.util.UUID;

/**
 * Atomically applies a Stripe status, terminal outbox event, and provider event acknowledgement.
 */
public final class PaymentIntentStatusUpdateApplier {
  private final PaymentWorkflowPersister workflow;

  public PaymentIntentStatusUpdateApplier(PaymentWorkflowPersister workflow) {
    this.workflow = workflow;
  }

  public StatusUpdateApplyResult apply(
      UUID paymentId,
      UUID consumerId,
      String webhookStripeEventId,
      PaymentStatusUpdate update,
      String stripeStatus,
      String providerCancellationReason,
      TerminalReason requestedCancellationReason) {
    return workflow.transaction(
        tx -> {
          var payment =
              requireNonNull(tx.load(paymentId), "Payment " + paymentId + " does not exist");
          if (payment.intentId() == null
              || payment.intentCreationState() != IntentCreationState.KNOWN) {
            throw new IllegalStateException(
                "Cannot apply a Stripe status before its payment intent is durably known");
          }
          var decision = PaymentStatusTransitions.providerStatus(payment.status(), update);
          return switch (decision) {
            case PaymentStatusDecision.ConflictingTerminalOutcome conflict ->
                new StatusUpdateApplyResult.ConflictingTerminalOutcome(
                    conflict.persistedStatus(), conflict.requestedStatus());
            case PaymentStatusDecision.NoChange ignored -> {
              if (payment.resolvesProviderStateReconciliationAfterVerifiedStatus()) {
                tx.clearVerifiedAwaitingCustomerReconciliation(paymentId);
              }
              var reason =
                  terminalReason(
                      payment,
                      payment.status(),
                      requestedCancellationReason,
                      providerCancellationReason);
              if (payment.status() == PaymentStatus.CANCELLED
                  && reason != null
                  && reason != TerminalReason.CAUSE_UNDETERMINED) {
                tx.resolveUndeterminedCancellation(paymentId, reason);
              }
              finish(
                  tx,
                  payment,
                  consumerId,
                  webhookStripeEventId,
                  stripeStatus,
                  providerCancellationReason,
                  payment.status(),
                  reason);
              yield new StatusUpdateApplyResult.Applied();
            }
            case PaymentStatusDecision.Change change -> {
              var next = change.statusChange().nextStatus();
              var reason =
                  terminalReason(
                      payment, next, requestedCancellationReason, providerCancellationReason);
              var result = tx.applyPaymentStatusChange(paymentId, change.statusChange(), reason);
              yield switch (result) {
                case PaymentStatusTransition.Updated ignored -> {
                  finish(
                      tx,
                      payment,
                      consumerId,
                      webhookStripeEventId,
                      stripeStatus,
                      providerCancellationReason,
                      next,
                      reason);
                  yield new StatusUpdateApplyResult.Applied();
                }
                case PaymentStatusTransition.MatchingTerminalOutcome ignored -> {
                  finish(
                      tx,
                      payment,
                      consumerId,
                      webhookStripeEventId,
                      stripeStatus,
                      providerCancellationReason,
                      next,
                      reason);
                  yield new StatusUpdateApplyResult.Applied();
                }
                case PaymentStatusTransition.ConflictingTerminalOutcome conflict ->
                    new StatusUpdateApplyResult.ConflictingTerminalOutcome(
                        conflict.persistedStatus(), conflict.requestedStatus());
                case PaymentStatusTransition.RefreshRequired ignored ->
                    new StatusUpdateApplyResult.RefreshRequired();
              };
            }
          };
        });
  }

  private void finish(
      PaymentWorkflowPersistence tx,
      PaymentWorkflowState payment,
      UUID consumerId,
      String explicitEventId,
      String status,
      String cancellationReason,
      PaymentStatus nextStatus,
      TerminalReason reason) {
    if (payment.lifecycleState().cancellationIsResolvedBy(nextStatus, reason))
      tx.markCancellationResolved(payment.paymentId());
    var intentId = requireNonNull(tx.load(payment.paymentId()).intentId());
    var eventId =
        explicitEventId != null
            ? explicitEventId
            : consumerId == null
                ? null
                : tx.findWebhookStripeEventId(payment.paymentId(), consumerId, intentId);
    if (eventId != null)
      tx.markWebhookStripeEventApplied(
          eventId, payment.paymentId(), intentId, status, cancellationReason);
  }

  private TerminalReason terminalReason(
      PaymentWorkflowState payment,
      PaymentStatus next,
      TerminalReason requested,
      String providerCancellationReason) {
    if (next != PaymentStatus.CANCELLED) return null;
    if (requested != null) return requested;
    if (payment.cancellationOrigin() != null) {
      var corroborated =
          corroboratedLocalCancellationReason(
              payment.cancellationOrigin(), providerCancellationReason);
      return corroborated == null ? TerminalReason.CAUSE_UNDETERMINED : corroborated;
    }
    if (payment.status() == PaymentStatus.CANCELLED && payment.reconciliationRequired()) {
      return TerminalReason.CAUSE_UNDETERMINED;
    }
    return TerminalReason.PROVIDER_CANCELLED;
  }
}
