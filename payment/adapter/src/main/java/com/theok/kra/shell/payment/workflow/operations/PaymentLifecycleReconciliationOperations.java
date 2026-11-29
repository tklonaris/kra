package com.theok.kra.shell.payment.workflow.operations;

import com.stripe.exception.StripeException;
import com.theok.kra.shell.payment.persistence.coordination.PaymentWorkflowPersister;
import com.theok.kra.shell.payment.workflow.operations.lifecycle.PaymentCancellationReconciler;
import com.theok.kra.shell.payment.workflow.operations.lifecycle.PaymentIntentStatusRefresher;
import com.theok.kra.shell.payment.workflow.operations.lifecycle.PaymentIntentStatusUpdateApplier;
import com.theok.kra.shell.payment.workflow.stripe.StripePaymentCancellation;
import com.theok.kra.shell.payment.workflow.stripe.StripePaymentGateway;
import com.theok.kra.shell.payment.workflow.temporal.PaymentWorkflowControlState;
import java.util.UUID;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Component;

/** Reconciles provider status, cancellation, checkout expiry and processing deadlines. */
@Component
@Profile("payments")
public class PaymentLifecycleReconciliationOperations {
  private final PaymentIntentStatusRefresher refresher;
  private final PaymentCancellationReconciler cancellations;

  public PaymentLifecycleReconciliationOperations(
      PaymentWorkflowPersister workflow, StripePaymentGateway stripe) {
    refresher =
        new PaymentIntentStatusRefresher(
            workflow, stripe, new PaymentIntentStatusUpdateApplier(workflow));
    cancellations =
        new PaymentCancellationReconciler(
            workflow, new StripePaymentCancellation(workflow, stripe, refresher), refresher);
  }

  public PaymentWorkflowControlState reconcileCancellation(UUID paymentId, UUID consumerId)
      throws StripeException {
    return cancellations.reconcile(paymentId, consumerId);
  }

  public PaymentWorkflowControlState reconcileCancellation(UUID paymentId) throws StripeException {
    return cancellations.reconcile(paymentId);
  }

  public PaymentWorkflowControlState refreshIntentStatus(UUID paymentId, UUID consumerId)
      throws StripeException {
    return refresher.refresh(paymentId, consumerId);
  }

  public PaymentWorkflowControlState refreshIntentStatus(UUID paymentId, String eventId)
      throws StripeException {
    return refresher.refresh(paymentId, null, eventId);
  }

  public PaymentWorkflowControlState refreshIntentStatus(
      UUID paymentId, UUID consumerId, String eventId) throws StripeException {
    return refresher.refresh(paymentId, consumerId, eventId);
  }

  public PaymentWorkflowControlState expire(UUID paymentId) throws StripeException {
    return cancellations.reconcile(paymentId);
  }

  public PaymentWorkflowControlState expireProcessingDeadline(UUID paymentId)
      throws StripeException {
    return refresher.expireProcessingDeadline(paymentId);
  }
}
