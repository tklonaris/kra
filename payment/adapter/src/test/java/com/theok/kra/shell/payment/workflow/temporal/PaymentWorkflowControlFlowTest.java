package com.theok.kra.shell.payment.workflow.temporal;

import static com.theok.kra.shell.payment.workflow.temporal.PaymentWorkflowTestSupport.TASK_QUEUE;
import static com.theok.kra.shell.payment.workflow.temporal.PaymentWorkflowTestSupport.completed;
import static com.theok.kra.shell.payment.workflow.temporal.PaymentWorkflowTestSupport.environmentOptions;
import static org.junit.jupiter.api.Assertions.assertEquals;

import io.temporal.client.WorkflowClient;
import io.temporal.client.WorkflowOptions;
import io.temporal.client.WorkflowStub;
import io.temporal.testing.TestWorkflowEnvironment;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class PaymentWorkflowControlFlowTest {
  @Test
  void signalsDuringTerminalCompletionAreDrained() {
    try (var environment = TestWorkflowEnvironment.newInstance(environmentOptions())) {
      var workflowId = "payment-workflow-" + UUID.randomUUID();
      var activities = new FinalDrainActivities(environment.getWorkflowClient(), workflowId);
      var worker = environment.newWorker(TASK_QUEUE);
      worker.registerWorkflowImplementationFactory(
          PaymentSagaWorkflow.class,
          () ->
              new PaymentWorkflowImpl(
                  Duration.ofSeconds(1), Duration.ofSeconds(1), 1, Duration.ofSeconds(1)));
      worker.registerActivitiesImplementations(activities);
      environment.start();

      var workflow = workflow(environment, workflowId);
      WorkflowClient.start(workflow::run, UUID.randomUUID());
      workflow.wake(UUID.randomUUID());
      WorkflowStub.fromTyped(workflow).getResult(Void.class);

      assertEquals(2, activities.processedWakeUps);
    }
  }

  @Test
  void continuesAsNewWithSameRequestAfterBoundedWakeUpHistory() {
    try (var environment = TestWorkflowEnvironment.newInstance(environmentOptions())) {
      var activities = new ContinuingActivities();
      var worker = environment.newWorker(TASK_QUEUE);
      worker.registerWorkflowImplementationFactory(
          PaymentSagaWorkflow.class,
          () ->
              new PaymentWorkflowImpl(
                  Duration.ofSeconds(1), Duration.ofSeconds(1), 1, Duration.ofSeconds(1)));
      worker.registerActivitiesImplementations(activities);
      environment.start();

      var requestId = UUID.randomUUID();
      var workflow = workflow(environment, null);
      WorkflowClient.start(workflow::run, requestId);
      for (int index = 0; index < 101; index++) workflow.wake(UUID.randomUUID());
      WorkflowStub.fromTyped(workflow).getResult(Void.class);

      assertEquals(List.of(requestId), activities.initialisedRequests);
      assertEquals(101, activities.processedWakeUps);
    }
  }

  @Test
  void checkoutExpiryUsesPaymentRequestId() {
    try (var environment = TestWorkflowEnvironment.newInstance(environmentOptions())) {
      var activities = new ExpiryActivities();
      var worker = environment.newWorker(TASK_QUEUE);
      worker.registerWorkflowImplementationFactory(
          PaymentSagaWorkflow.class,
          () ->
              new PaymentWorkflowImpl(
                  Duration.ofSeconds(1), Duration.ofSeconds(1), 1, Duration.ofSeconds(1)));
      worker.registerActivitiesImplementations(activities);
      environment.start();

      var requestId = UUID.randomUUID();
      var workflow = workflow(environment, null);
      WorkflowClient.start(workflow::run, requestId);
      workflow.wake(UUID.randomUUID());
      WorkflowStub.fromTyped(workflow).getResult(Void.class);

      assertEquals(requestId, activities.expiredRequestId);
    }
  }

  private static PaymentSagaWorkflow workflow(
      TestWorkflowEnvironment environment, String workflowId) {
    var options = WorkflowOptions.newBuilder().setTaskQueue(TASK_QUEUE);
    if (workflowId != null) options.setWorkflowId(workflowId);
    return environment
        .getWorkflowClient()
        .newWorkflowStub(PaymentSagaWorkflow.class, options.build());
  }

  private static final class FinalDrainActivities
      extends PaymentWorkflowTestSupport.ActivitiesStub {
    private final WorkflowClient client;
    private final String workflowId;
    private int processedWakeUps;

    private FinalDrainActivities(WorkflowClient client, String workflowId) {
      this.client = client;
      this.workflowId = workflowId;
    }

    @Override
    public PaymentWorkflowControlState processWakeUp(UUID requestId, UUID eventId) {
      if (++processedWakeUps == 1) {
        client.newWorkflowStub(PaymentSagaWorkflow.class, workflowId).wake(UUID.randomUUID());
      }
      return completed();
    }
  }

  private static final class ContinuingActivities
      extends PaymentWorkflowTestSupport.ActivitiesStub {
    private final List<UUID> initialisedRequests = new ArrayList<>();
    private int processedWakeUps;

    @Override
    public PaymentWorkflowControlState initialise(UUID requestId) {
      initialisedRequests.add(requestId);
      return completed();
    }

    @Override
    public PaymentWorkflowControlState processWakeUp(UUID requestId, UUID eventId) {
      processedWakeUps++;
      return new PaymentWorkflowControlState(
          false, false, false, Duration.ofHours(1), Duration.ZERO);
    }
  }

  private static final class ExpiryActivities extends PaymentWorkflowTestSupport.ActivitiesStub {
    private UUID expiredRequestId;

    @Override
    public PaymentWorkflowControlState processWakeUp(UUID requestId, UUID eventId) {
      return new PaymentWorkflowControlState(false, false, false, Duration.ZERO, Duration.ZERO);
    }

    @Override
    public PaymentWorkflowControlState expire(UUID requestId) {
      expiredRequestId = requestId;
      return completed();
    }
  }
}
