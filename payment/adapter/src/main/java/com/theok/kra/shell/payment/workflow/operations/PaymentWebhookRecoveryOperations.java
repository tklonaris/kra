package com.theok.kra.shell.payment.workflow.operations;

import static java.util.Objects.requireNonNull;

import com.stripe.exception.StripeException;
import com.theok.kra.shell.payment.persistence.coordination.PaymentWorkflowPersister;
import com.theok.kra.shell.payment.workflow.temporal.PaymentWorkflowControlState;
import java.util.UUID;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Component;

/** Recovers an intent from an associated Stripe event without searches or another create. */
@Component
@Profile("payments")
public class PaymentWebhookRecoveryOperations {
  private final PaymentWorkflowPersister workflow;
  private final PaymentLifecycleReconciliationOperations lifecycle;
  private final PaymentUncertainIntentRecoveryOperations uncertain;

  public PaymentWebhookRecoveryOperations(
      PaymentWorkflowPersister workflow,
      PaymentLifecycleReconciliationOperations lifecycle,
      PaymentUncertainIntentRecoveryOperations uncertain) {
    this.workflow = workflow;
    this.lifecycle = lifecycle;
    this.uncertain = uncertain;
  }

  public PaymentWorkflowControlState applyWebhook(UUID paymentId, UUID consumerId)
      throws StripeException {
    uncertain.recoverFromWebhook(paymentId, consumerId);
    var refreshed = lifecycle.refreshIntentStatus(paymentId, consumerId);
    return refreshed.complete()
        ? refreshed
        : lifecycle.reconcileCancellation(paymentId, consumerId);
  }

  public PaymentWorkflowControlState awaitRecovery(UUID paymentId) {
    return PaymentWorkflowControlState.from(
        requireNonNull(
            workflow.transaction(tx -> tx.load(paymentId)),
            "Payment " + paymentId + " does not exist"));
  }
}
