package com.theok.kra.shell.payment.workflow.operations;

import static java.util.Objects.requireNonNull;

import com.stripe.exception.StripeException;
import com.theok.kra.shell.payment.persistence.coordination.PaymentWorkflowPersister;
import com.theok.kra.shell.payment.persistence.delivery.PaymentConsumerEventPersister;
import com.theok.kra.shell.payment.workflow.temporal.PaymentWorkflowControlState;
import java.util.UUID;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Component;

/** Thin Temporal activity facade over focused payment workflow operations. */
@Component
@Profile("payments")
public class PaymentWorkflowActivityOperations {
  private final PaymentWorkflowPersister workflow;
  private final PaymentIntentCreationOperations creation;
  private final PaymentWebhookRecoveryOperations webhook;
  private final PaymentLifecycleReconciliationOperations lifecycle;
  private final PaymentConsumerEventPersister events;

  public PaymentWorkflowActivityOperations(
      PaymentWorkflowPersister workflow,
      PaymentIntentCreationOperations creation,
      PaymentWebhookRecoveryOperations webhook,
      PaymentLifecycleReconciliationOperations lifecycle,
      PaymentConsumerEventPersister events) {
    this.workflow = workflow;
    this.creation = creation;
    this.webhook = webhook;
    this.lifecycle = lifecycle;
    this.events = events;
  }

  public PaymentWorkflowControlState initialise(UUID requestId) throws StripeException {
    var paymentId = workflow.transaction(tx -> tx.registerPayment(requestId));
    return paymentId == null
        ? PaymentWorkflowControlState.completed()
        : creation.initialise(paymentId);
  }

  public PaymentWorkflowControlState processWakeUp(UUID requestId, UUID eventId)
      throws StripeException {
    var event = requireNonNull(events.load(eventId), "Unknown payment wake-up " + eventId);
    if (!event.paymentRequestId().equals(requestId)) {
      throw new IllegalStateException(
          "Wake-up " + eventId + " belongs to a different payment request");
    }
    return switch (event.eventType()) {
      case REQUEST_ACCEPTED, RETRY_REQUESTED -> initialise(requestId);
      case CANCELLATION_REQUESTED ->
          event.paymentId() == null
              ? initialise(requestId)
              : lifecycle.reconcileCancellation(event.paymentId());
      case WEBHOOK_RECEIVED ->
          webhook.applyWebhook(
              requireNonNull(event.paymentId(), "Webhook wake-up " + eventId + " has no payment"),
              eventId);
      case SUCCEEDED, CANCELLED ->
          throw new IllegalStateException(
              "Terminal notification " + eventId + " must not wake a saga");
    };
  }

  public PaymentWorkflowControlState reconcile(UUID requestId) throws StripeException {
    var paymentId =
        workflow.transaction(
            tx -> {
              var payment = tx.loadByRequestId(requestId);
              return payment == null ? null : payment.paymentId();
            });
    return paymentId == null ? initialise(requestId) : creation.reconcileIntentCreation(paymentId);
  }

  public PaymentWorkflowControlState awaitWebhookRecovery(UUID requestId) {
    return webhook.awaitRecovery(paymentIdForRequest(requestId));
  }

  public PaymentWorkflowControlState expire(UUID requestId) throws StripeException {
    return lifecycle.expire(paymentIdForRequest(requestId));
  }

  public PaymentWorkflowControlState expireProcessingDeadline(UUID requestId)
      throws StripeException {
    return lifecycle.expireProcessingDeadline(paymentIdForRequest(requestId));
  }

  public PaymentWorkflowControlState requireReconciliation(UUID requestId, String reason) {
    return workflow.transaction(
        tx -> {
          var payment = tx.loadByRequestIdAfterLockingRequest(requestId);
          if (payment == null) {
            tx.markRequestOnlyOperationalFailure(requestId, reason);
            return PaymentWorkflowControlState.completed();
          }
          tx.markReconciliationRequired(payment.paymentId(), reason);
          return PaymentWorkflowControlState.from(requireNonNull(tx.load(payment.paymentId())));
        });
  }

  public void markOperationalFailure(UUID requestId, String reason) {
    workflow.transaction(
        tx -> {
          var payment = tx.loadByRequestIdAfterLockingRequest(requestId);
          if (payment == null) tx.markRequestOnlyOperationalFailure(requestId, reason);
          else tx.markOperationalFailure(payment.paymentId(), reason);
          return null;
        });
  }

  private UUID paymentIdForRequest(UUID requestId) {
    return workflow.transaction(
        tx ->
            requireNonNull(
                    tx.loadByRequestId(requestId),
                    "Payment request " + requestId + " has no payment")
                .paymentId());
  }
}
