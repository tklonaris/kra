package com.theok.kra.shell.payment.workflow.temporal;

import io.temporal.activity.ActivityInterface;
import io.temporal.activity.ActivityMethod;
import java.util.UUID;

@ActivityInterface
public interface PaymentSagaActivities {
  @ActivityMethod
  PaymentWorkflowControlState initialise(UUID requestId);

  @ActivityMethod
  PaymentWorkflowControlState processWakeUp(UUID requestId, UUID consumerEventId);

  @ActivityMethod
  PaymentWorkflowControlState reconcile(UUID requestId);

  @ActivityMethod
  PaymentWorkflowControlState requireReconciliation(UUID requestId, String reason);

  @ActivityMethod
  PaymentWorkflowControlState expire(UUID requestId);

  @ActivityMethod
  PaymentWorkflowControlState expireProcessingDeadline(UUID requestId);
}
