package com.theok.kra.shell.payment.workflow.stripe;

import static com.theok.kra.shell.payment.workflow.stripe.StripeCancellationReason.corroboratedLocalCancellationReason;

import com.stripe.exception.StripeException;
import com.stripe.model.PaymentIntent;
import com.stripe.net.RequestOptions;
import com.stripe.param.PaymentIntentCancelParams;
import com.theok.kra.core.payment.domain.TerminalReason;
import com.theok.kra.shell.payment.persistence.coordination.PaymentWorkflowPersister;
import com.theok.kra.shell.payment.workflow.operations.lifecycle.PaymentIntentStatusRefresher;
import com.theok.kra.shell.payment.workflow.operations.lifecycle.PaymentProviderStatePersistenceFailure;
import java.util.Locale;
import java.util.Set;
import java.util.UUID;

/** Performs Stripe cancellation I/O and persists the resulting provider facts. */
public final class StripePaymentCancellation {
  private static final Set<String> CANCELLABLE =
      Set.of(
          "requires_payment_method",
          "requires_capture",
          "requires_confirmation",
          "requires_action");
  private static final Set<String> FINAL_OR_PROCESSING =
      Set.of("succeeded", "canceled", "processing");
  private final PaymentWorkflowPersister workflow;
  private final StripePaymentGateway stripe;
  private final PaymentIntentStatusRefresher refresher;

  public StripePaymentCancellation(
      PaymentWorkflowPersister workflow,
      StripePaymentGateway stripe,
      PaymentIntentStatusRefresher refresher) {
    this.workflow = workflow;
    this.stripe = stripe;
    this.refresher = refresher;
  }

  public PaymentIntent retrieve(String intentId) throws StripeException {
    return stripe.retrieve(intentId);
  }

  public boolean isCancellable(PaymentIntent intent) {
    return CANCELLABLE.contains(intent.getStatus());
  }

  public void applyAlreadyCancelled(
      UUID paymentId,
      UUID consumerId,
      String intentId,
      PaymentIntent intent,
      TerminalReason claimed)
      throws StripeException {
    var reason = corroboratedLocalCancellationReason(claimed, intent.getCancellationReason());
    if (reason == null)
      reason =
          claimed == null ? TerminalReason.PROVIDER_CANCELLED : TerminalReason.CAUSE_UNDETERMINED;
    refresher.applyWithRefresh(paymentId, consumerId, intentId, intent, reason);
  }

  public void reconcileAfterClaim(
      UUID paymentId, UUID consumerId, String intentId, TerminalReason reason)
      throws StripeException {
    var current = retrieve(intentId);
    if ("canceled".equals(current.getStatus())) {
      applyAlreadyCancelled(paymentId, consumerId, intentId, current, reason);
    } else if (isCancellable(current)) {
      cancelAndApply(paymentId, consumerId, intentId, reason);
    } else {
      applyNonCancellableStatus(paymentId, consumerId, intentId, current, reason);
    }
  }

  public void applyNonCancellableStatus(
      UUID paymentId,
      UUID consumerId,
      String intentId,
      PaymentIntent intent,
      TerminalReason requestedReason)
      throws StripeException {
    if (!FINAL_OR_PROCESSING.contains(intent.getStatus())) {
      try {
        workflow.transaction(
            tx -> {
              tx.markReconciliationRequired(
                  paymentId,
                  "Stripe status " + intent.getStatus() + " could not be safely cancelled");
              return null;
            });
      } catch (Exception failure) {
        throw new PaymentProviderStatePersistenceFailure(paymentId, failure);
      }
    } else {
      refresher.applyWithRefresh(paymentId, consumerId, intentId, intent, requestedReason);
    }
  }

  private void cancelAndApply(
      UUID paymentId, UUID consumerId, String intentId, TerminalReason reason)
      throws StripeException {
    PaymentIntent cancelled;
    try {
      cancelled =
          stripe.cancel(
              intentId,
              cancellationParams(reason),
              RequestOptions.builder()
                  .setIdempotencyKey(
                      "kra-payment-cancel-"
                          + paymentId
                          + "-"
                          + reason.name().toLowerCase(Locale.ROOT))
                  .build());
    } catch (StripeException failure) {
      var reconciled = retrieve(intentId);
      var resolved =
          "canceled".equals(reconciled.getStatus())
              ? corroboratedLocalCancellationReason(reason, reconciled.getCancellationReason())
              : null;
      if ("canceled".equals(reconciled.getStatus()) && resolved == null) {
        resolved = TerminalReason.CAUSE_UNDETERMINED;
      }
      refresher.applyWithRefresh(paymentId, consumerId, intentId, reconciled, resolved);
      if (isCancellable(reconciled)) throw failure;
      return;
    }
    refresher.applyWithRefresh(paymentId, consumerId, intentId, cancelled, reason);
  }

  private PaymentIntentCancelParams cancellationParams(TerminalReason reason) {
    var stripeReason =
        switch (reason) {
          case CUSTOMER_CANCELLED ->
              PaymentIntentCancelParams.CancellationReason.REQUESTED_BY_CUSTOMER;
          case CHECKOUT_EXPIRED -> PaymentIntentCancelParams.CancellationReason.ABANDONED;
          default ->
              throw new IllegalArgumentException(
                  "Only locally claimed cancellations have Stripe parameters");
        };
    return PaymentIntentCancelParams.builder().setCancellationReason(stripeReason).build();
  }
}
