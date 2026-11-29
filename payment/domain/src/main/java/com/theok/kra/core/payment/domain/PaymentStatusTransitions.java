package com.theok.kra.core.payment.domain;

/**
 * Pure status transition policy; persistence applies the resulting expected-state change
 * atomically.
 */
public final class PaymentStatusTransitions {
  private PaymentStatusTransitions() {}

  public static PaymentStatusDecision providerStatus(
      PaymentStatus status, PaymentStatusUpdate statusUpdate) {
    var requested =
        switch (statusUpdate) {
          case AWAITING_CUSTOMER -> PaymentStatus.AWAITING_CUSTOMER;
          case PROCESSING -> PaymentStatus.PROCESSING;
          case SUCCEEDED -> PaymentStatus.SUCCEEDED;
          case CANCELLED -> PaymentStatus.CANCELLED;
        };
    return transitionTo(status, requested);
  }

  public static PaymentStatusChange intentCreated(PaymentStatus status) {
    return switch (transitionTo(status, PaymentStatus.AWAITING_CUSTOMER)) {
      case PaymentStatusDecision.Change(var statusChange) -> statusChange;
      case PaymentStatusDecision.NoChange ignored ->
          throw new IllegalStateException("Payment status " + status + " cannot await customer");
      case PaymentStatusDecision.ConflictingTerminalOutcome ignored ->
          throw new IllegalStateException(
              "Payment status " + status + " conflicts with awaiting customer");
    };
  }

  static PaymentStatusChange change(PaymentStatus expectedStatus, PaymentStatus nextStatus) {
    return new ExpectedPaymentStatusChange(expectedStatus, nextStatus);
  }

  private static PaymentStatusDecision transitionTo(
      PaymentStatus status, PaymentStatus requestedStatus) {
    if (status.terminal() && requestedStatus.terminal() && requestedStatus != status) {
      return new PaymentStatusDecision.ConflictingTerminalOutcome(status, requestedStatus);
    }
    if (status.terminal() || requestedStatus == status) {
      return new PaymentStatusDecision.NoChange();
    }
    if (requestedStatus == PaymentStatus.AWAITING_CUSTOMER && status != PaymentStatus.REQUESTED) {
      return new PaymentStatusDecision.NoChange();
    }
    return new PaymentStatusDecision.Change(change(status, requestedStatus));
  }
}
