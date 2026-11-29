package com.theok.kra.shell.payment.persistence.lifecycle;

import static com.theok.kra.shell.payment.generated.jooq.Tables.PAYMENT;
import static java.util.Objects.requireNonNull;

import com.theok.kra.core.payment.domain.IntentCreationState;
import com.theok.kra.core.payment.domain.PaymentStatusChange;
import com.theok.kra.core.payment.domain.TerminalReason;
import com.theok.kra.shell.payment.persistence.coordination.PaymentStatusTransition;
import com.theok.kra.shell.payment.persistence.coordination.PaymentWorkflowLoader;
import com.theok.kra.shell.payment.persistence.request.LockedPaymentRequest;
import com.theok.kra.shell.payment.persistence.request.PaymentRequestLifecycleEventType;
import com.theok.kra.shell.payment.persistence.request.PaymentRequestStatePersister;
import java.util.UUID;
import org.jooq.DSLContext;
import org.jooq.impl.DSL;

/** Transaction-scoped guarded status transitions and idempotent outcome classification. */
public final class PaymentStatusTransitionPersister {
  private final DSLContext dsl;
  private final PaymentWorkflowLoader loader;
  private final PaymentRequestStatePersister requestStates;

  public PaymentStatusTransitionPersister(DSLContext dsl, PaymentWorkflowLoader loader) {
    this.dsl = dsl;
    this.loader = loader;
    this.requestStates = new PaymentRequestStatePersister(dsl);
  }

  public PaymentStatusTransition update(
      UUID paymentId, PaymentStatusChange change, TerminalReason terminalReason) {
    var request = requestStates.lockRequestByPaymentId(paymentId);
    var current = change.expectedStatus();
    var next = change.nextStatus();
    int updated;
    switch (next) {
      case CANCELLED -> {
        var reason = requireNonNull(terminalReason, "Cancelled payments require a terminal reason");
        updated =
            dsl.update(PAYMENT)
                .set(PAYMENT.STATUS, next.name())
                .set(PAYMENT.TERMINAL_REASON, reason.name())
                .set(PAYMENT.RECONCILIATION_REQUIRED, reason == TerminalReason.CAUSE_UNDETERMINED)
                .set(
                    PAYMENT.RECONCILIATION_REASON,
                    reason == TerminalReason.CAUSE_UNDETERMINED
                        ? "cancellation cause requires reconciliation"
                        : (String) null)
                .where(PAYMENT.ID.eq(paymentId))
                .and(PAYMENT.STATUS.eq(current.name()))
                .execute();
      }
      case SUCCEEDED ->
          updated =
              dsl.update(PAYMENT)
                  .set(PAYMENT.STATUS, next.name())
                  .set(PAYMENT.TERMINAL_REASON, (String) null)
                  .set(PAYMENT.RECONCILIATION_REQUIRED, false)
                  .set(PAYMENT.RECONCILIATION_REASON, (String) null)
                  .where(PAYMENT.ID.eq(paymentId))
                  .and(PAYMENT.STATUS.eq(current.name()))
                  .execute();
      default ->
          updated =
              dsl.update(PAYMENT)
                  .set(PAYMENT.STATUS, next.name())
                  .where(PAYMENT.ID.eq(paymentId))
                  .and(PAYMENT.STATUS.eq(current.name()))
                  .execute();
    }
    return complete(paymentId, request, change, terminalReason, updated);
  }

  public PaymentStatusTransition finalizeWithoutProviderIntent(
      UUID paymentId, PaymentStatusChange change, TerminalReason origin) {
    if (!origin.isLocalCancellation()) {
      throw new IllegalArgumentException(
          "Only local cancellation reasons can be finalised without a provider intent");
    }
    var request = requestStates.lockRequestByPaymentId(paymentId);
    var updated =
        dsl.update(PAYMENT)
            .set(PAYMENT.STATUS, change.nextStatus().name())
            .set(PAYMENT.TERMINAL_REASON, origin.name())
            .set(PAYMENT.CANCELLATION_ATTEMPTED_AT, DSL.currentOffsetDateTime())
            .set(PAYMENT.CANCELLATION_RESOLVED_AT, DSL.currentOffsetDateTime())
            .where(PAYMENT.ID.eq(paymentId))
            .and(PAYMENT.STATUS.eq(change.expectedStatus().name()))
            .and(PAYMENT.PROVIDER_PAYMENT_ID.isNull())
            .and(PAYMENT.INTENT_CREATION_STATE.eq(IntentCreationState.NOT_STARTED.name()))
            .execute();
    return complete(paymentId, request, change, origin, updated);
  }

  private PaymentStatusTransition complete(
      UUID paymentId,
      LockedPaymentRequest request,
      PaymentStatusChange change,
      TerminalReason reason,
      int updated) {
    var persisted =
        requireNonNull(loader.load(paymentId), "Payment " + paymentId + " does not exist");
    if (updated == 1) {
      var nextRequest =
          request
              .status()
              .nextForPaymentStatus(change.nextStatus(), persisted.reconciliationRequired());
      requestStates.transition(
          request, nextRequest, PaymentRequestLifecycleEventType.PAYMENT_STATUS_CHANGED, null);
      PaymentLifecycleEvents.insert(
          dsl,
          paymentId,
          PaymentLifecycleEventType.STATUS_CHANGED,
          change,
          reason,
          persisted.reconciliationRequired());
      return new PaymentStatusTransition.Updated();
    }
    if (persisted.status() == change.nextStatus() && change.nextStatus().terminal()) {
      return new PaymentStatusTransition.MatchingTerminalOutcome();
    }
    if (persisted.status().terminal()) {
      return new PaymentStatusTransition.ConflictingTerminalOutcome(
          persisted.status(), change.nextStatus());
    }
    return new PaymentStatusTransition.RefreshRequired(persisted.status());
  }
}
