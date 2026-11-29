package com.theok.kra.shell.payment.workflow.temporal;

import com.theok.kra.shell.payment.workflow.operations.TerminalPaymentOutcomeInconsistency;
import io.temporal.activity.ActivityOptions;
import io.temporal.common.RetryOptions;
import io.temporal.failure.ActivityFailure;
import io.temporal.failure.ApplicationFailure;
import io.temporal.workflow.Workflow;
import java.time.Duration;
import java.util.LinkedHashSet;
import java.util.UUID;
import java.util.function.Supplier;

/** Temporal-only coordination; business changes are delegated to transactional activities. */
public final class PaymentWorkflowImpl implements PaymentSagaWorkflow {
  private static final int MAXIMUM_EVENTS_PER_EXECUTION = 100;
  private final PaymentSagaActivities activities;
  private final Duration reconciliationInterval;
  private final LinkedHashSet<UUID> pendingEventIds = new LinkedHashSet<>();
  private int processedWakeUpCount;
  private int reconciliationCycleCount;

  public PaymentWorkflowImpl(
      Duration activityStartToCloseTimeout,
      Duration activityScheduleToCloseTimeout,
      int activityMaximumAttempts,
      Duration reconciliationInterval) {
    this.reconciliationInterval = reconciliationInterval;
    var retry =
        RetryOptions.newBuilder()
            .setInitialInterval(Duration.ofMinutes(1))
            .setBackoffCoefficient(2.0)
            .setMaximumInterval(Duration.ofMinutes(2))
            .setMaximumAttempts(activityMaximumAttempts)
            .build();
    this.activities =
        Workflow.newActivityStub(
            PaymentSagaActivities.class,
            ActivityOptions.newBuilder()
                .setStartToCloseTimeout(activityStartToCloseTimeout)
                .setScheduleToCloseTimeout(activityScheduleToCloseTimeout)
                .setRetryOptions(retry)
                .build());
  }

  @Override
  public void run(UUID requestId) {
    PaymentWorkflowControlState state;
    if (Workflow.getInfo().getContinuedExecutionRunId().isPresent()) {
      state = initialiseOrRequireReconciliation(requestId);
    } else {
      Workflow.await(() -> !pendingEventIds.isEmpty());
      state = drain(requestId);
      if (state == null) throw new IllegalStateException("Payment workflow requires a wake-up");
    }
    continueAsNewIfHistoryIsLarge(requestId, state);
    while (!state.complete() || !pendingEventIds.isEmpty()) {
      var wait =
          state.reconciliationRequired()
              ? reconciliationInterval
              : state.awaitingProcessingOutcome() ? state.processingWait() : state.checkoutWait();
      var signalled =
          !pendingEventIds.isEmpty() || Workflow.await(wait, () -> !pendingEventIds.isEmpty());
      if (signalled) {
        state = drain(requestId);
        if (state == null) throw new IllegalStateException("Signalled workflow has no wake-up");
      } else if (state.reconciliationRequired()) {
        reconciliationCycleCount++;
        state =
            runTimerActivity(
                requestId, state, "reconciliation", () -> activities.reconcile(requestId));
      } else if (state.awaitingProcessingOutcome()) {
        state =
            runTimerActivity(
                requestId,
                state,
                "processing deadline",
                () -> activities.expireProcessingDeadline(requestId));
      } else {
        state =
            runTimerActivity(
                requestId, state, "checkout deadline", () -> activities.expire(requestId));
      }
      continueAsNewIfHistoryIsLarge(requestId, state);
    }
  }

  @Override
  public void wake(UUID eventId) {
    pendingEventIds.add(eventId);
  }

  private PaymentWorkflowControlState initialiseOrRequireReconciliation(UUID requestId) {
    try {
      return activities.initialise(requestId);
    } catch (ActivityFailure failure) {
      return requireReconciliationOrKeepActive(
          requestId,
          failure,
          "Temporal continuation initialisation exhausted: " + failure.getClass().getSimpleName(),
          PaymentWorkflowControlState.awaitingReconciliation());
    }
  }

  private PaymentWorkflowControlState runTimerActivity(
      UUID requestId,
      PaymentWorkflowControlState previous,
      String operation,
      Supplier<PaymentWorkflowControlState> action) {
    try {
      return action.get();
    } catch (ActivityFailure failure) {
      return requireReconciliationOrKeepActive(
          requestId,
          failure,
          "Temporal %s activity exhausted: %s"
              .formatted(operation, failure.getClass().getSimpleName()),
          previous.withReconciliationRequired());
    }
  }

  private PaymentWorkflowControlState drain(UUID requestId) {
    PaymentWorkflowControlState result = null;
    while (!pendingEventIds.isEmpty()) {
      var eventId = pendingEventIds.iterator().next();
      pendingEventIds.remove(eventId);
      try {
        result = activities.processWakeUp(requestId, eventId);
      } catch (ActivityFailure failure) {
        result =
            requireReconciliationOrKeepActive(
                requestId,
                failure,
                "Temporal wake-up activity exhausted: " + failure.getClass().getSimpleName(),
                PaymentWorkflowControlState.awaitingReconciliation());
      }
      processedWakeUpCount++;
    }
    return result;
  }

  private PaymentWorkflowControlState requireReconciliationOrKeepActive(
      UUID requestId,
      ActivityFailure failure,
      String reason,
      PaymentWorkflowControlState fallback) {
    if (terminalInconsistency(failure)) throw failure;
    try {
      return activities.requireReconciliation(requestId, reason);
    } catch (ActivityFailure reconciliationFailure) {
      if (terminalInconsistency(reconciliationFailure)) throw reconciliationFailure;
      return fallback;
    }
  }

  private boolean terminalInconsistency(ActivityFailure failure) {
    return failure.getCause() instanceof ApplicationFailure application
        && TerminalPaymentOutcomeInconsistency.FAILURE_TYPE.equals(application.getType());
  }

  private void continueAsNewIfHistoryIsLarge(UUID requestId, PaymentWorkflowControlState state) {
    if (!state.complete()
        && pendingEventIds.isEmpty()
        && processedWakeUpCount + reconciliationCycleCount >= MAXIMUM_EVENTS_PER_EXECUTION) {
      Workflow.continueAsNew(requestId);
    }
  }
}
