package com.theok.kra.shell.payment.workflow.temporal;

import com.theok.kra.platform.database.json.JooqJsonSupport;
import io.temporal.client.WorkflowClientOptions;
import io.temporal.common.converter.DefaultDataConverter;
import io.temporal.common.converter.JacksonJsonPayloadConverter;
import io.temporal.testing.TestEnvironmentOptions;
import java.time.Duration;
import java.util.UUID;

final class PaymentWorkflowTestSupport {
  static final String TASK_QUEUE = "payment-workflow-test";

  private PaymentWorkflowTestSupport() {}

  static TestEnvironmentOptions environmentOptions() {
    return TestEnvironmentOptions.newBuilder()
        .setWorkflowClientOptions(
            WorkflowClientOptions.newBuilder()
                .setDataConverter(
                    DefaultDataConverter.newDefaultInstance()
                        .withPayloadConverterOverrides(
                            new JacksonJsonPayloadConverter(JooqJsonSupport.objectMapper())))
                .build())
        .build();
  }

  static PaymentWorkflowControlState completed() {
    return new PaymentWorkflowControlState(true, false, false, Duration.ZERO, Duration.ZERO);
  }

  static PaymentWorkflowControlState reconciliation() {
    return new PaymentWorkflowControlState(false, false, true, Duration.ZERO, Duration.ZERO);
  }

  abstract static class ActivitiesStub implements PaymentSagaActivities {
    @Override
    public PaymentWorkflowControlState initialise(UUID requestId) {
      throw new AssertionError("Unexpected initialisation");
    }

    @Override
    public PaymentWorkflowControlState processWakeUp(UUID requestId, UUID eventId) {
      throw new AssertionError("Unexpected wake-up");
    }

    @Override
    public PaymentWorkflowControlState requireReconciliation(UUID requestId, String reason) {
      throw new AssertionError("Unexpected reconciliation failure");
    }

    @Override
    public PaymentWorkflowControlState reconcile(UUID requestId) {
      throw new AssertionError("Unexpected timer reconciliation");
    }

    @Override
    public PaymentWorkflowControlState expire(UUID requestId) {
      throw new AssertionError("Unexpected checkout expiry");
    }

    @Override
    public PaymentWorkflowControlState expireProcessingDeadline(UUID requestId) {
      throw new AssertionError("Unexpected processing deadline expiry");
    }
  }
}
