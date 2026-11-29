package com.theok.kra.shell.payment.workflow.temporal;

import io.temporal.workflow.SignalMethod;
import io.temporal.workflow.WorkflowInterface;
import io.temporal.workflow.WorkflowMethod;
import java.util.UUID;

@WorkflowInterface
public interface PaymentSagaWorkflow {
  @WorkflowMethod
  void run(UUID paymentRequestId);

  /** A broker delivery is a wake-up; activities resolve its meaning from durable state. */
  @SignalMethod
  void wake(UUID consumerEventId);
}
