package com.theok.kra.shell.payment.workflow.operations.lifecycle;

import static com.theok.kra.shell.payment.workflow.operations.StripePaymentIntentVerification.matchesKnownPayment;
import static java.util.Objects.requireNonNull;

import com.stripe.exception.StripeException;
import com.stripe.model.PaymentIntent;
import com.theok.kra.core.payment.domain.PaymentStatusUpdate;
import com.theok.kra.core.payment.domain.TerminalReason;
import com.theok.kra.shell.payment.persistence.coordination.PaymentWorkflowPersister;
import com.theok.kra.shell.payment.persistence.coordination.PaymentWorkflowState;
import com.theok.kra.shell.payment.workflow.operations.RetryablePaymentTransitionConflict;
import com.theok.kra.shell.payment.workflow.operations.TerminalPaymentOutcomeInconsistency;
import com.theok.kra.shell.payment.workflow.stripe.StripePaymentGateway;
import com.theok.kra.shell.payment.workflow.temporal.PaymentWorkflowControlState;
import java.util.UUID;

/** Retrieves provider facts and retries one guarded durable status application after a race. */
public final class PaymentIntentStatusRefresher {
  private final PaymentWorkflowPersister workflow;
  private final StripePaymentGateway stripe;
  private final PaymentIntentStatusUpdateApplier applier;

  public PaymentIntentStatusRefresher(
      PaymentWorkflowPersister workflow,
      StripePaymentGateway stripe,
      PaymentIntentStatusUpdateApplier applier) {
    this.workflow = workflow;
    this.stripe = stripe;
    this.applier = applier;
  }

  public PaymentWorkflowControlState refresh(UUID paymentId, UUID consumerId, String eventId)
      throws StripeException {
    var payment = loadRequired(paymentId);
    if (payment.intentId() == null) return PaymentWorkflowControlState.from(payment);
    applyWithRefresh(
        paymentId,
        consumerId,
        payment.intentId(),
        stripe.retrieve(payment.intentId()),
        null,
        eventId);
    return PaymentWorkflowControlState.from(loadRequired(paymentId));
  }

  public PaymentWorkflowControlState refresh(UUID paymentId, UUID consumerId)
      throws StripeException {
    return refresh(paymentId, consumerId, null);
  }

  public PaymentWorkflowControlState expireProcessingDeadline(UUID paymentId)
      throws StripeException {
    return expireProcessingDeadline(paymentId, null);
  }

  public PaymentWorkflowControlState expireProcessingDeadline(UUID paymentId, UUID consumerId)
      throws StripeException {
    var state = refresh(paymentId, consumerId);
    if (!state.complete()) {
      try {
        workflow.transaction(
            tx -> {
              tx.markReconciliationRequired(paymentId, "processing deadline elapsed");
              return null;
            });
      } catch (Exception failure) {
        throw new PaymentProviderStatePersistenceFailure(paymentId, failure);
      }
    }
    return PaymentWorkflowControlState.from(loadRequired(paymentId));
  }

  public PaymentIntent applyWithRefresh(
      UUID paymentId,
      UUID consumerId,
      String intentId,
      PaymentIntent initial,
      TerminalReason requestedReason,
      String eventId)
      throws StripeException {
    verify(paymentId, intentId, initial);
    var first = applyProviderFact(paymentId, consumerId, eventId, initial, requestedReason);
    return switch (first) {
      case StatusUpdateApplyResult.Applied ignored -> initial;
      case StatusUpdateApplyResult.ConflictingTerminalOutcome conflict ->
          throw new TerminalPaymentOutcomeInconsistency(
              conflict.persistedStatus(), conflict.requestedStatus());
      case StatusUpdateApplyResult.RefreshRequired ignored -> {
        var refreshed = stripe.retrieve(intentId);
        verify(paymentId, intentId, refreshed);
        var second = applyProviderFact(paymentId, consumerId, eventId, refreshed, requestedReason);
        yield switch (second) {
          case StatusUpdateApplyResult.Applied ignoredAgain -> refreshed;
          case StatusUpdateApplyResult.ConflictingTerminalOutcome conflict ->
              throw new TerminalPaymentOutcomeInconsistency(
                  conflict.persistedStatus(), conflict.requestedStatus());
          case StatusUpdateApplyResult.RefreshRequired ignoredAgain ->
              throw new RetryablePaymentTransitionConflict(paymentId);
        };
      }
    };
  }

  public PaymentIntent applyWithRefresh(
      UUID paymentId,
      UUID consumerId,
      String intentId,
      PaymentIntent initial,
      TerminalReason requestedReason)
      throws StripeException {
    return applyWithRefresh(paymentId, consumerId, intentId, initial, requestedReason, null);
  }

  private StatusUpdateApplyResult applyProviderFact(
      UUID paymentId,
      UUID consumerId,
      String eventId,
      PaymentIntent intent,
      TerminalReason requestedReason) {
    try {
      var update = statusUpdate(intent.getStatus());
      if (update == null) {
        workflow.transaction(
            tx -> {
              tx.markReconciliationRequired(
                  paymentId,
                  "Stripe status " + intent.getStatus() + " requires explicit reconciliation");
              return null;
            });
        return new StatusUpdateApplyResult.Applied();
      }
      return applier.apply(
          paymentId,
          consumerId,
          eventId,
          update,
          intent.getStatus(),
          intent.getCancellationReason(),
          requestedReason);
    } catch (Exception failure) {
      throw new PaymentProviderStatePersistenceFailure(paymentId, failure);
    }
  }

  private void verify(UUID paymentId, String intentId, PaymentIntent intent) {
    if (!matchesKnownPayment(intent, intentId, loadRequired(paymentId))) {
      throw new IllegalStateException("Stripe payment intent does not match payment " + paymentId);
    }
  }

  private PaymentWorkflowState loadRequired(UUID paymentId) {
    return requireNonNull(
        workflow.transaction(tx -> tx.load(paymentId)), "Payment " + paymentId + " does not exist");
  }

  private PaymentStatusUpdate statusUpdate(String status) {
    return switch (status) {
      case "succeeded" -> PaymentStatusUpdate.SUCCEEDED;
      case "canceled" -> PaymentStatusUpdate.CANCELLED;
      case "processing" -> PaymentStatusUpdate.PROCESSING;
      case "requires_action", "requires_confirmation", "requires_payment_method" ->
          PaymentStatusUpdate.AWAITING_CUSTOMER;
      default -> null;
    };
  }
}
