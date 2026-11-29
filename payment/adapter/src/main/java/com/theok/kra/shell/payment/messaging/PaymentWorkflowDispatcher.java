package com.theok.kra.shell.payment.messaging;

import com.theok.kra.shell.payment.configuration.PaymentTemporalProperties;
import com.theok.kra.shell.payment.persistence.delivery.PaymentConsumerEvent;
import com.theok.kra.shell.payment.workflow.temporal.PaymentSagaWorkflow;
import io.temporal.api.enums.v1.WorkflowIdConflictPolicy;
import io.temporal.api.enums.v1.WorkflowIdReusePolicy;
import io.temporal.client.WorkflowClient;
import io.temporal.client.WorkflowOptions;
import io.temporal.client.WorkflowStub;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Component;

/** Client-side Temporal hand-off. Broker acknowledgement is owned by the listener. */
@Component
@Profile("payments")
@ConditionalOnProperty(value = "payments.worker.enabled", havingValue = "true")
public class PaymentWorkflowDispatcher {
  private final WorkflowClient client;
  private final PaymentTemporalProperties properties;

  public PaymentWorkflowDispatcher(WorkflowClient client, PaymentTemporalProperties properties) {
    this.client = client;
    this.properties = properties;
  }

  public void dispatch(PaymentConsumerEvent event) {
    var workflow =
        client.newWorkflowStub(
            PaymentSagaWorkflow.class,
            WorkflowOptions.newBuilder()
                .setWorkflowId("payment-request-" + event.paymentRequestId())
                .setTaskQueue(properties.taskQueue())
                .setWorkflowIdConflictPolicy(
                    WorkflowIdConflictPolicy.WORKFLOW_ID_CONFLICT_POLICY_USE_EXISTING)
                .setWorkflowIdReusePolicy(
                    WorkflowIdReusePolicy.WORKFLOW_ID_REUSE_POLICY_ALLOW_DUPLICATE)
                .build());
    WorkflowStub.fromTyped(workflow)
        .signalWithStart(
            "wake",
            new Object[] {event.consumerEventId()},
            new Object[] {event.paymentRequestId()});
  }
}
