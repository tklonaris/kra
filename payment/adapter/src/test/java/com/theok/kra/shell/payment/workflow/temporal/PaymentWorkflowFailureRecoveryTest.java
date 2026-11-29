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
import java.util.UUID;
import org.junit.jupiter.api.Test;

class PaymentWorkflowFailureRecoveryTest {
  @Test
  void exhaustedWakeUpFailureRequiresDurableReconciliation() {
    try (var environment = TestWorkflowEnvironment.newInstance(environmentOptions())) {
      var activities = new WakeUpFailureActivities();
      startWorker(environment, activities);
      var workflow = workflow(environment);
      WorkflowClient.start(workflow::run, UUID.randomUUID());
      workflow.wake(UUID.randomUUID());
      WorkflowStub.fromTyped(workflow).getResult(Void.class);
      assertEquals(1, activities.reconciliationRequests);
    }
  }

  @Test
  void exhaustedWakeUpAndReconciliationFailuresRemainRecoverableByTimer() {
    try (var environment = TestWorkflowEnvironment.newInstance(environmentOptions())) {
      var activities = new WakeUpAndReconciliationFailureActivities();
      startWorker(environment, activities);
      var workflow = workflow(environment);
      WorkflowClient.start(workflow::run, UUID.randomUUID());
      workflow.wake(UUID.randomUUID());
      WorkflowStub.fromTyped(workflow).getResult(Void.class);
      assertEquals(1, activities.reconciliationAttempts);
      assertEquals(1, activities.timerReconciliations);
    }
  }

  private static void startWorker(
      TestWorkflowEnvironment environment, PaymentSagaActivities activities) {
    var worker = environment.newWorker(TASK_QUEUE);
    worker.registerWorkflowImplementationFactory(
        PaymentSagaWorkflow.class,
        () ->
            new PaymentWorkflowImpl(
                Duration.ofSeconds(1), Duration.ofSeconds(1), 1, Duration.ZERO));
    worker.registerActivitiesImplementations(activities);
    environment.start();
  }

  private static PaymentSagaWorkflow workflow(TestWorkflowEnvironment environment) {
    return environment
        .getWorkflowClient()
        .newWorkflowStub(
            PaymentSagaWorkflow.class,
            WorkflowOptions.newBuilder().setTaskQueue(TASK_QUEUE).build());
  }

  private static final class WakeUpFailureActivities
      extends PaymentWorkflowTestSupport.ActivitiesStub {
    private int reconciliationRequests;

    @Override
    public PaymentWorkflowControlState processWakeUp(UUID requestId, UUID eventId) {
      throw new IllegalStateException("Temporary database persistence failure");
    }

    @Override
    public PaymentWorkflowControlState requireReconciliation(UUID requestId, String reason) {
      reconciliationRequests++;
      return completed();
    }
  }

  private static final class WakeUpAndReconciliationFailureActivities
      extends PaymentWorkflowTestSupport.ActivitiesStub {
    private int reconciliationAttempts;
    private int timerReconciliations;

    @Override
    public PaymentWorkflowControlState processWakeUp(UUID requestId, UUID eventId) {
      throw new IllegalStateException("Temporary database outage");
    }

    @Override
    public PaymentWorkflowControlState requireReconciliation(UUID requestId, String reason) {
      reconciliationAttempts++;
      throw new IllegalStateException("Database remains unavailable");
    }

    @Override
    public PaymentWorkflowControlState reconcile(UUID requestId) {
      timerReconciliations++;
      return completed();
    }
  }
}
