package com.theok.kra.shell.payment.persistence.lifecycle;

import static com.theok.kra.shell.payment.generated.jooq.Tables.PAYMENT;
import static java.util.Objects.requireNonNull;

import com.theok.kra.core.payment.domain.IntentCreationState;
import com.theok.kra.core.payment.domain.PaymentStatus;
import com.theok.kra.core.payment.domain.TerminalReason;
import com.theok.kra.shell.payment.persistence.coordination.PaymentCancellationDecision;
import com.theok.kra.shell.payment.persistence.coordination.PaymentCancellationOriginClaim;
import com.theok.kra.shell.payment.persistence.coordination.PaymentWorkflowLoader;
import com.theok.kra.shell.payment.persistence.coordination.PaymentWorkflowState;
import com.theok.kra.shell.payment.persistence.request.PaymentRequestLifecycleEventType;
import com.theok.kra.shell.payment.persistence.request.PaymentRequestStatePersister;
import java.util.Objects;
import java.util.UUID;
import org.jooq.DSLContext;
import org.jooq.impl.DSL;

/** Transaction-scoped local cancellation decisions, claims, and resolution markers. */
public final class PaymentCancellationPersister {
  private final DSLContext dsl;
  private final PaymentWorkflowLoader loader;
  private final PaymentRequestStatePersister requestStates;

  public PaymentCancellationPersister(DSLContext dsl, PaymentWorkflowLoader loader) {
    this.dsl = dsl;
    this.loader = loader;
    this.requestStates = new PaymentRequestStatePersister(dsl);
  }

  public PaymentCancellationDecision decisionFor(UUID paymentId) {
    return decisionFor(
        requireNonNull(loader.load(paymentId), "Payment " + paymentId + " does not exist"));
  }

  public PaymentCancellationDecision decisionFor(PaymentWorkflowState payment) {
    var reason = payment.cancellationOrigin();
    if (reason == null) {
      reason =
          payment.cancellationRequested()
              ? TerminalReason.CUSTOMER_CANCELLED
              : payment.checkoutExpiryApplies() ? TerminalReason.CHECKOUT_EXPIRED : null;
    }
    if (payment.requiresTerminalCancellationCauseReconciliation()) {
      return new PaymentCancellationDecision.ReconcileTerminalProviderState(payment);
    }
    if (payment.status().terminal() || reason == null) {
      return new PaymentCancellationDecision.NoAction(payment);
    }
    if (payment.intentId() == null
        && payment.intentCreationState() == IntentCreationState.NOT_STARTED) {
      return new PaymentCancellationDecision.FinalizeWithoutProviderIntent(payment, reason);
    }
    if (payment.intentId() == null) {
      return new PaymentCancellationDecision.ReconcileUnrecordedProviderIntent(payment, reason);
    }
    return new PaymentCancellationDecision.ReconcileProviderIntent(payment, reason);
  }

  public PaymentCancellationOriginClaim claimOrigin(
      UUID paymentId, String expectedIntentId, TerminalReason origin) {
    if (!origin.isLocalCancellation())
      throw new IllegalArgumentException("Only local cancellation reasons can be claimed");
    var requestOrigin = requestStates.lockRequestByPaymentId(paymentId).cancellationOrigin();
    if (requestOrigin != origin) {
      return requestOrigin == null
          ? new PaymentCancellationOriginClaim.NoLongerEligible()
          : new PaymentCancellationOriginClaim.ConflictingOrigin();
    }
    var terminal = PaymentStatus.terminalStatuses().stream().map(Enum::name).toList();
    var claimed =
        dsl.update(PAYMENT)
                .set(PAYMENT.CANCELLATION_ATTEMPTED_AT, DSL.currentOffsetDateTime())
                .where(PAYMENT.ID.eq(paymentId))
                .and(PAYMENT.STATUS.notIn(terminal))
                .and(
                    expectedIntentId == null
                        ? PAYMENT.PROVIDER_PAYMENT_ID.isNull()
                        : PAYMENT.PROVIDER_PAYMENT_ID.eq(expectedIntentId))
                .and(PAYMENT.CANCELLATION_ATTEMPTED_AT.isNull())
                .execute()
            == 1;
    if (claimed) {
      PaymentLifecycleEvents.insert(
          dsl, paymentId, PaymentLifecycleEventType.CANCELLATION_ORIGIN_CLAIMED);
      return new PaymentCancellationOriginClaim.Claimed();
    }
    var persisted =
        requireNonNull(loader.load(paymentId), "Payment " + paymentId + " does not exist");
    if (persisted.status().terminal() || !Objects.equals(persisted.intentId(), expectedIntentId)) {
      return new PaymentCancellationOriginClaim.NoLongerEligible();
    }
    if (persisted.cancellationOrigin() == origin) {
      return new PaymentCancellationOriginClaim.AlreadyClaimedAndActive();
    }
    if (persisted.cancellationOrigin() == null) {
      throw new IllegalStateException(
          "Cancellation origin claim was not applied to an eligible payment");
    }
    return new PaymentCancellationOriginClaim.ConflictingOrigin();
  }

  public boolean resolveUndetermined(UUID paymentId, TerminalReason reason) {
    if (!reason.resolvesUndeterminedCancellation()) throw new IllegalArgumentException();
    var request = requestStates.lockRequestByPaymentId(paymentId);
    var updated =
        dsl.update(PAYMENT)
            .set(PAYMENT.TERMINAL_REASON, reason.name())
            .set(PAYMENT.RECONCILIATION_REQUIRED, false)
            .set(PAYMENT.RECONCILIATION_REASON, (String) null)
            .where(PAYMENT.ID.eq(paymentId))
            .and(PAYMENT.STATUS.eq(PaymentStatus.CANCELLED.name()))
            .and(PAYMENT.TERMINAL_REASON.eq(TerminalReason.CAUSE_UNDETERMINED.name()))
            .and(PAYMENT.RECONCILIATION_REQUIRED)
            .execute();
    if (updated != 1) return false;
    var payment =
        requireNonNull(loader.load(paymentId), "Payment " + paymentId + " does not exist");
    requestStates.transition(
        request,
        request.status().nextForPaymentStatus(payment.status(), payment.reconciliationRequired()),
        PaymentRequestLifecycleEventType.CANCELLATION_CAUSE_RESOLVED,
        null);
    PaymentLifecycleEvents.insert(
        dsl,
        paymentId,
        PaymentLifecycleEventType.CANCELLATION_CAUSE_RESOLVED,
        PaymentStatus.CANCELLED,
        reason,
        false);
    return true;
  }

  public boolean markOperationalFailureIfUndeterminedCancellation(UUID paymentId, String reason) {
    var request = requestStates.lockRequestByPaymentId(paymentId);
    var payment =
        requireNonNull(loader.load(paymentId), "Payment " + paymentId + " does not exist");
    if (!payment.requiresTerminalCancellationCauseReconciliation()) return false;
    requestStates.markOperationalFailure(request, reason);
    return true;
  }

  public void markResolved(UUID paymentId) {
    dsl.update(PAYMENT)
        .set(PAYMENT.CANCELLATION_RESOLVED_AT, DSL.currentOffsetDateTime())
        .where(PAYMENT.ID.eq(paymentId))
        .and(PAYMENT.STATUS.in(PaymentStatus.terminalStatuses().stream().map(Enum::name).toList()))
        .and(PAYMENT.CANCELLATION_RESOLVED_AT.isNull())
        .execute();
  }
}
