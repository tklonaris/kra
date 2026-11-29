package com.theok.kra.shell.payment.persistence.coordination;

import com.theok.kra.core.payment.domain.IntentCreationState;
import com.theok.kra.core.payment.domain.PaymentLifecycleState;
import com.theok.kra.core.payment.domain.PaymentStatus;
import com.theok.kra.core.payment.domain.TerminalReason;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.UUID;

/** Joined request/payment projection used only by workflow persistence operations. */
public record PaymentWorkflowState(
    UUID paymentId,
    UUID paymentRequestId,
    long amountMinor,
    String currency,
    PaymentStatus status,
    TerminalReason terminalReason,
    String intentId,
    Instant checkoutDeadlineAt,
    Instant processingDeadlineAt,
    boolean cancellationRequested,
    TerminalReason cancellationOrigin,
    IntentCreationState intentCreationState,
    UUID creationOperationId,
    String stripeIdempotencyKey,
    String creationRequestFingerprint,
    OffsetDateTime creationAttemptedAt,
    boolean reconciliationRequired,
    Instant databaseNow) {
  public PaymentLifecycleState lifecycleState() {
    return new PaymentLifecycleState(
        status, intentCreationState, intentId != null, cancellationRequested, cancellationOrigin);
  }

  public boolean checkoutExpired() {
    return !databaseNow.isBefore(checkoutDeadlineAt);
  }

  /** Checkout expiry applies only before processing begins. */
  public boolean checkoutExpiryApplies() {
    return status.checkoutExpiryApplies() && checkoutExpired();
  }

  /** A verified unchanged customer-waiting fact resolves ordinary provider-state uncertainty. */
  public boolean resolvesProviderStateReconciliationAfterVerifiedStatus() {
    return status == PaymentStatus.AWAITING_CUSTOMER
        && reconciliationRequired
        && !cancellationRequested;
  }

  /** A cancelled payment requires its provider cancellation cause to be corroborated. */
  public boolean requiresTerminalCancellationCauseReconciliation() {
    return status == PaymentStatus.CANCELLED
        && terminalReason == TerminalReason.CAUSE_UNDETERMINED
        && reconciliationRequired;
  }

  /** A verified webhook may recover only a durably uncertain, unrecorded provider intent. */
  public boolean mayRecoverUncertainProviderIntent() {
    return status == PaymentStatus.REQUESTED
        && intentId == null
        && intentCreationState == IntentCreationState.UNCERTAIN
        && reconciliationRequired;
  }
}
