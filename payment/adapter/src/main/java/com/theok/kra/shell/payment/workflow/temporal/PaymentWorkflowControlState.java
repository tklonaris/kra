package com.theok.kra.shell.payment.workflow.temporal;

import static java.util.Objects.requireNonNull;

import com.theok.kra.core.payment.domain.PaymentStatus;
import com.theok.kra.shell.payment.persistence.coordination.PaymentWorkflowState;
import java.time.Duration;

public record PaymentWorkflowControlState(
    boolean complete,
    boolean awaitingProcessingOutcome,
    boolean reconciliationRequired,
    Duration checkoutWait,
    Duration processingWait) {
  public PaymentWorkflowControlState {
    requireNonNull(checkoutWait, "checkoutWait");
    requireNonNull(processingWait, "processingWait");
  }

  public static PaymentWorkflowControlState completed() {
    return new PaymentWorkflowControlState(true, false, false, Duration.ZERO, Duration.ZERO);
  }

  public static PaymentWorkflowControlState awaitingReconciliation() {
    return new PaymentWorkflowControlState(false, false, true, Duration.ZERO, Duration.ZERO);
  }

  public static PaymentWorkflowControlState from(PaymentWorkflowState state) {
    return new PaymentWorkflowControlState(
        state.status().terminal() && !state.reconciliationRequired(),
        state.status() == PaymentStatus.PROCESSING,
        state.reconciliationRequired(),
        positive(Duration.between(state.databaseNow(), state.checkoutDeadlineAt())),
        positive(Duration.between(state.databaseNow(), state.processingDeadlineAt())));
  }

  public PaymentWorkflowControlState withReconciliationRequired() {
    return new PaymentWorkflowControlState(
        complete, awaitingProcessingOutcome, true, checkoutWait, processingWait);
  }

  private static Duration positive(Duration duration) {
    return duration.isNegative() ? Duration.ZERO : duration;
  }
}
