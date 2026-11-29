package com.theok.kra.shell.payment.workflow.temporal;

import com.stripe.exception.StripeException;
import com.theok.kra.shell.payment.workflow.operations.PaymentCreationRequiresReconciliation;
import com.theok.kra.shell.payment.workflow.operations.PaymentWorkflowActivityOperations;
import com.theok.kra.shell.payment.workflow.operations.RetryablePaymentTransitionConflict;
import com.theok.kra.shell.payment.workflow.operations.TerminalPaymentOutcomeInconsistency;
import com.theok.kra.shell.payment.workflow.operations.lifecycle.PaymentProviderStatePersistenceFailure;
import io.temporal.activity.Activity;
import io.temporal.failure.ApplicationFailure;
import java.util.UUID;

public final class PaymentWorkflowActivitiesImpl implements PaymentSagaActivities {
  private final PaymentWorkflowActivityOperations operations;
  private final int maximumAttempts;

  public PaymentWorkflowActivitiesImpl(
      PaymentWorkflowActivityOperations operations, int maximumAttempts) {
    this.operations = operations;
    this.maximumAttempts = maximumAttempts;
  }

  @Override
  public PaymentWorkflowControlState initialise(UUID requestId) {
    return activity(
        requestId,
        () -> {
          try {
            return operations.initialise(requestId);
          } catch (PaymentCreationRequiresReconciliation ignored) {
            return operations.awaitWebhookRecovery(requestId);
          }
        });
  }

  @Override
  public PaymentWorkflowControlState processWakeUp(UUID requestId, UUID consumerId) {
    return activity(
        requestId,
        () -> {
          try {
            return operations.processWakeUp(requestId, consumerId);
          } catch (PaymentCreationRequiresReconciliation ignored) {
            return operations.awaitWebhookRecovery(requestId);
          }
        });
  }

  @Override
  public PaymentWorkflowControlState reconcile(UUID requestId) {
    return activity(requestId, () -> operations.reconcile(requestId));
  }

  @Override
  public PaymentWorkflowControlState requireReconciliation(UUID requestId, String reason) {
    return activity(requestId, () -> operations.requireReconciliation(requestId, reason));
  }

  @Override
  public PaymentWorkflowControlState expire(UUID requestId) {
    return activity(requestId, () -> operations.expire(requestId));
  }

  @Override
  public PaymentWorkflowControlState expireProcessingDeadline(UUID requestId) {
    return activity(requestId, () -> operations.expireProcessingDeadline(requestId));
  }

  private PaymentWorkflowControlState activity(UUID requestId, ActivityWork work) {
    try {
      return work.apply();
    } catch (TerminalPaymentOutcomeInconsistency failure) {
      operations.markOperationalFailure(requestId, failure.getMessage());
      throw ApplicationFailure.newNonRetryableFailureWithCause(
          failure.getMessage(), TerminalPaymentOutcomeInconsistency.FAILURE_TYPE, failure);
    } catch (Exception failure) {
      if (failure instanceof PaymentProviderStatePersistenceFailure
          || failure instanceof RetryablePaymentTransitionConflict
          || failure instanceof StripeException) {
        if (Activity.getExecutionContext().getInfo().getAttempt() < maximumAttempts) {
          if (failure instanceof RuntimeException runtime) throw runtime;
          throw new RuntimeException(failure);
        }
        var control =
            operations.requireReconciliation(
                requestId,
                "Payment workflow operation failed after %s attempts: %s"
                    .formatted(maximumAttempts, failure.getClass().getSimpleName()));
        return control.complete() ? control : operations.awaitWebhookRecovery(requestId);
      }
      if (failure instanceof RuntimeException runtime) throw runtime;
      throw new RuntimeException(failure);
    }
  }

  @FunctionalInterface
  private interface ActivityWork {
    PaymentWorkflowControlState apply() throws Exception;
  }
}
