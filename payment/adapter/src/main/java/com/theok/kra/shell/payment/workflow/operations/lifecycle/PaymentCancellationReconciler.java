package com.theok.kra.shell.payment.workflow.operations.lifecycle;

import static java.util.Objects.requireNonNull;

import com.stripe.exception.StripeException;
import com.theok.kra.shell.payment.persistence.coordination.PaymentCancellationDecision;
import com.theok.kra.shell.payment.persistence.coordination.PaymentCancellationOriginClaim;
import com.theok.kra.shell.payment.persistence.coordination.PaymentStatusTransition;
import com.theok.kra.shell.payment.persistence.coordination.PaymentWorkflowPersister;
import com.theok.kra.shell.payment.persistence.coordination.PaymentWorkflowState;
import com.theok.kra.shell.payment.workflow.operations.RetryablePaymentTransitionConflict;
import com.theok.kra.shell.payment.workflow.operations.TerminalPaymentOutcomeInconsistency;
import com.theok.kra.shell.payment.workflow.stripe.StripePaymentCancellation;
import com.theok.kra.shell.payment.workflow.temporal.PaymentWorkflowControlState;
import java.util.UUID;

/** Coordinates durable cancellation decisions; Stripe I/O lives in StripePaymentCancellation. */
public final class PaymentCancellationReconciler {
  private final PaymentWorkflowPersister workflow;
  private final StripePaymentCancellation stripe;
  private final PaymentIntentStatusRefresher refresher;

  public PaymentCancellationReconciler(
      PaymentWorkflowPersister workflow,
      StripePaymentCancellation stripe,
      PaymentIntentStatusRefresher refresher) {
    this.workflow = workflow;
    this.stripe = stripe;
    this.refresher = refresher;
  }

  public PaymentWorkflowControlState reconcile(UUID paymentId, UUID consumerId)
      throws StripeException {
    var decision = workflow.transaction(tx -> tx.cancellationDecision(paymentId));
    return switch (decision) {
      case PaymentCancellationDecision.NoAction(var payment) ->
          PaymentWorkflowControlState.from(payment);
      case PaymentCancellationDecision.FinalizeWithoutProviderIntent local ->
          finalizeWithoutIntent(paymentId, local);
      case PaymentCancellationDecision.ReconcileUnrecordedProviderIntent uncertain -> {
        workflow.transaction(
            tx -> {
              tx.markReconciliationRequired(
                  paymentId,
                  uncertain.reason().name()
                      + " requires reconciliation of unrecorded provider intent");
              return null;
            });
        yield PaymentWorkflowControlState.from(load(paymentId));
      }
      case PaymentCancellationDecision.ReconcileTerminalProviderState terminal ->
          reconcileTerminal(paymentId, consumerId, terminal);
      case PaymentCancellationDecision.ReconcileProviderIntent known ->
          reconcileKnownIntent(paymentId, consumerId, known);
    };
  }

  public PaymentWorkflowControlState reconcile(UUID paymentId) throws StripeException {
    return reconcile(paymentId, null);
  }

  private PaymentWorkflowControlState reconcileTerminal(
      UUID paymentId,
      UUID consumerId,
      PaymentCancellationDecision.ReconcileTerminalProviderState decision)
      throws StripeException {
    if (decision.payment().intentId() == null) {
      return completeWithOperationalFailure(
          paymentId, "Cancelled payment has no intent to verify its terminal cause");
    }
    var refreshed = refresher.refresh(paymentId, consumerId);
    return refreshed.reconciliationRequired()
        ? completeWithOperationalFailure(
            paymentId, "Verified Stripe cancellation did not determine its terminal cause")
        : refreshed;
  }

  private PaymentWorkflowControlState completeWithOperationalFailure(
      UUID paymentId, String reason) {
    var escalated =
        workflow.transaction(
            tx -> tx.markOperationalFailureIfUndeterminedCancellation(paymentId, reason));
    return escalated
        ? PaymentWorkflowControlState.completed()
        : PaymentWorkflowControlState.from(load(paymentId));
  }

  private PaymentWorkflowControlState reconcileKnownIntent(
      UUID paymentId, UUID consumerId, PaymentCancellationDecision.ReconcileProviderIntent decision)
      throws StripeException {
    var intentId = requireNonNull(decision.payment().intentId());
    var claim =
        workflow.transaction(
            tx -> tx.claimCancellationOrigin(paymentId, intentId, decision.reason()));
    switch (claim) {
      case PaymentCancellationOriginClaim.NoLongerEligible ignored -> {
        return PaymentWorkflowControlState.from(load(paymentId));
      }
      case PaymentCancellationOriginClaim.ConflictingOrigin ignored ->
          throw new IllegalStateException(
              "Payment " + paymentId + " has a conflicting cancellation origin");
      case PaymentCancellationOriginClaim.Claimed ignored -> {}
      case PaymentCancellationOriginClaim.AlreadyClaimedAndActive ignored -> {}
    }
    stripe.reconcileAfterClaim(paymentId, consumerId, intentId, decision.reason());
    return PaymentWorkflowControlState.from(load(paymentId));
  }

  private PaymentWorkflowControlState finalizeWithoutIntent(
      UUID paymentId, PaymentCancellationDecision.FinalizeWithoutProviderIntent decision) {
    var payment = decision.payment();
    var change = payment.lifecycleState().cancelWithoutProviderIntent();
    return workflow.transaction(
        tx -> {
          var result = tx.finalizeWithoutProviderIntent(paymentId, change, decision.reason());
          return switch (result) {
            case PaymentStatusTransition.Updated ignored ->
                PaymentWorkflowControlState.from(requireNonNull(tx.load(paymentId)));
            case PaymentStatusTransition.MatchingTerminalOutcome ignored -> {
              tx.markCancellationResolved(paymentId);
              yield PaymentWorkflowControlState.from(requireNonNull(tx.load(paymentId)));
            }
            case PaymentStatusTransition.ConflictingTerminalOutcome conflict ->
                throw new TerminalPaymentOutcomeInconsistency(
                    conflict.persistedStatus(), conflict.requestedStatus());
            case PaymentStatusTransition.RefreshRequired ignored ->
                throw new RetryablePaymentTransitionConflict(paymentId);
          };
        });
  }

  private PaymentWorkflowState load(UUID paymentId) {
    return requireNonNull(
        workflow.transaction(tx -> tx.load(paymentId)), "Payment " + paymentId + " does not exist");
  }
}
