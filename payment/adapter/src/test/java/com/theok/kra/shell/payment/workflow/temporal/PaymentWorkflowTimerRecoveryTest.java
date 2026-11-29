package com.theok.kra.shell.payment.workflow.temporal;

import static com.theok.kra.shell.payment.workflow.temporal.PaymentWorkflowTestSupport.TASK_QUEUE;
import static com.theok.kra.shell.payment.workflow.temporal.PaymentWorkflowTestSupport.completed;
import static com.theok.kra.shell.payment.workflow.temporal.PaymentWorkflowTestSupport.environmentOptions;
import static com.theok.kra.shell.payment.workflow.temporal.PaymentWorkflowTestSupport.reconciliation;
import static org.junit.jupiter.api.Assertions.assertEquals;

import io.temporal.client.WorkflowClient;
import io.temporal.client.WorkflowOptions;
import io.temporal.client.WorkflowStub;
import io.temporal.testing.TestWorkflowEnvironment;
import java.time.Duration;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class PaymentWorkflowTimerRecoveryTest {
  @Test
  void unresolvedReconciliationIsRetriedBeforeCompletion() {
    try (var environment = TestWorkflowEnvironment.newInstance(environmentOptions())) {
      var activities = new ReconciliationActivities();
      startWorker(environment, activities);
      var requestId = UUID.randomUUID();
      runToCompletion(environment, requestId);
      assertEquals(requestId, activities.reconciledRequestId);
    }
  }

  @Test
  void exhaustedReconciliationTimerRemainsRecoverable() {
    assertExhaustedTimerActivityIsRecovered(TimerFailureMode.RECONCILIATION);
  }

  @Test
  void exhaustedCheckoutTimerRemainsRecoverable() {
    assertExhaustedTimerActivityIsRecovered(TimerFailureMode.CHECKOUT_EXPIRY);
  }

  @Test
  void exhaustedProcessingTimerRemainsRecoverable() {
    assertExhaustedTimerActivityIsRecovered(TimerFailureMode.PROCESSING_EXPIRY);
  }

  private static void assertExhaustedTimerActivityIsRecovered(TimerFailureMode mode) {
    try (var environment = TestWorkflowEnvironment.newInstance(environmentOptions())) {
      var activities = new TimerFailureActivities(mode);
      startWorker(environment, activities);
      runToCompletion(environment, UUID.randomUUID());
      assertEquals(1, activities.reconciliationRequests);
      assertEquals(2, activities.timerAttempts);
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

  private static void runToCompletion(TestWorkflowEnvironment environment, UUID requestId) {
    var workflow =
        environment
            .getWorkflowClient()
            .newWorkflowStub(
                PaymentSagaWorkflow.class,
                WorkflowOptions.newBuilder().setTaskQueue(TASK_QUEUE).build());
    WorkflowClient.start(workflow::run, requestId);
    workflow.wake(UUID.randomUUID());
    WorkflowStub.fromTyped(workflow).getResult(Void.class);
  }

  private static final class ReconciliationActivities
      extends PaymentWorkflowTestSupport.ActivitiesStub {
    private UUID reconciledRequestId;

    @Override
    public PaymentWorkflowControlState processWakeUp(UUID requestId, UUID eventId) {
      return reconciliation();
    }

    @Override
    public PaymentWorkflowControlState reconcile(UUID requestId) {
      reconciledRequestId = requestId;
      return completed();
    }
  }

  private enum TimerFailureMode {
    RECONCILIATION,
    CHECKOUT_EXPIRY,
    PROCESSING_EXPIRY
  }

  private static final class TimerFailureActivities
      extends PaymentWorkflowTestSupport.ActivitiesStub {
    private final TimerFailureMode mode;
    private int reconciliationRequests;
    private int timerAttempts;

    private TimerFailureActivities(TimerFailureMode mode) {
      this.mode = mode;
    }

    @Override
    public PaymentWorkflowControlState processWakeUp(UUID requestId, UUID eventId) {
      return switch (mode) {
        case RECONCILIATION -> reconciliation();
        case CHECKOUT_EXPIRY ->
            new PaymentWorkflowControlState(false, false, false, Duration.ZERO, Duration.ZERO);
        case PROCESSING_EXPIRY ->
            new PaymentWorkflowControlState(false, true, false, Duration.ZERO, Duration.ZERO);
      };
    }

    @Override
    public PaymentWorkflowControlState reconcile(UUID requestId) {
      return timerAttempt();
    }

    @Override
    public PaymentWorkflowControlState requireReconciliation(UUID requestId, String reason) {
      reconciliationRequests++;
      return reconciliation();
    }

    @Override
    public PaymentWorkflowControlState expire(UUID requestId) {
      return mode == TimerFailureMode.CHECKOUT_EXPIRY ? timerAttempt() : completed();
    }

    @Override
    public PaymentWorkflowControlState expireProcessingDeadline(UUID requestId) {
      return mode == TimerFailureMode.PROCESSING_EXPIRY ? timerAttempt() : completed();
    }

    private PaymentWorkflowControlState timerAttempt() {
      if (++timerAttempts == 1) throw new IllegalStateException("Temporary timer activity failure");
      return completed();
    }
  }
}
