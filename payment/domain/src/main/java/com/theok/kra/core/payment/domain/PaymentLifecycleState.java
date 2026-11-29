package com.theok.kra.core.payment.domain;

import static java.util.Objects.requireNonNull;

/** Durable lifecycle facts needed to make cancellation decisions and apply their outcomes. */
public record PaymentLifecycleState(
    PaymentStatus status,
    IntentCreationState intentCreationState,
    boolean providerIntentRecorded,
    boolean cancellationRequested,
    TerminalReason cancellationOrigin) {
  public PaymentLifecycleState {
    requireNonNull(status, "status");
    requireNonNull(intentCreationState, "intentCreationState");
  }

  /** A provider-intent request is permitted only for an active, uncancelled payment. */
  public boolean permitsProviderIntentCreation(boolean checkoutExpired) {
    return status == PaymentStatus.REQUESTED
        && !providerIntentRecorded
        && !cancellationRequested
        && !checkoutExpired;
  }

  public PaymentStatusChange cancelWithoutProviderIntent() {
    if (status != PaymentStatus.REQUESTED) {
      throw new IllegalStateException(
          "Only requested payments may be cancelled without a provider intent");
    }
    if (intentCreationState != IntentCreationState.NOT_STARTED) {
      throw new IllegalStateException(
          "A payment with an attempted provider intent cannot be cancelled locally");
    }
    if (providerIntentRecorded) {
      throw new IllegalStateException(
          "A payment with a provider intent cannot be cancelled locally");
    }
    return PaymentStatusTransitions.change(status, PaymentStatus.CANCELLED);
  }

  /** A locally claimed cancellation is settled only by a determinate terminal outcome. */
  public boolean cancellationIsResolvedBy(
      PaymentStatus resultingStatus, TerminalReason resultingTerminalReason) {
    if (cancellationOrigin == null) {
      return false;
    }
    return switch (resultingStatus) {
      case SUCCEEDED -> true;
      case CANCELLED ->
          resultingTerminalReason != null
              && resultingTerminalReason != TerminalReason.CAUSE_UNDETERMINED;
      default -> false;
    };
  }
}
