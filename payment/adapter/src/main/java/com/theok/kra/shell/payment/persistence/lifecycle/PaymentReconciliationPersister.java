package com.theok.kra.shell.payment.persistence.lifecycle;

import static com.theok.kra.shell.payment.generated.jooq.Tables.PAYMENT;

import com.theok.kra.core.payment.domain.IntentCreationState;
import com.theok.kra.core.payment.domain.PaymentRequestStatus;
import com.theok.kra.core.payment.domain.PaymentStatus;
import com.theok.kra.shell.payment.persistence.request.PaymentRequestLifecycleEventType;
import com.theok.kra.shell.payment.persistence.request.PaymentRequestStatePersister;
import java.util.UUID;
import org.jooq.DSLContext;

/** Transaction-scoped durable reconciliation classification and marking. */
public final class PaymentReconciliationPersister {
  private final DSLContext dsl;
  private final PaymentRequestStatePersister requestStates;

  public PaymentReconciliationPersister(DSLContext dsl) {
    this.dsl = dsl;
    this.requestStates = new PaymentRequestStatePersister(dsl);
  }

  public void markRequired(UUID paymentId, String reason) {
    var request = requestStates.lockRequestByPaymentId(paymentId);
    var terminal = PaymentStatus.terminalStatuses().stream().map(Enum::name).toList();
    var updated =
        dsl.update(PAYMENT)
            .set(PAYMENT.RECONCILIATION_REQUIRED, true)
            .set(PAYMENT.RECONCILIATION_REASON, reason)
            .where(PAYMENT.ID.eq(paymentId))
            .and(PAYMENT.RECONCILIATION_REQUIRED.isFalse())
            .and(PAYMENT.STATUS.notIn(terminal))
            .execute();
    if (updated == 1) {
      requestStates.transition(
          request,
          PaymentRequestStatus.RECONCILING_PROVIDER_STATE,
          PaymentRequestLifecycleEventType.RECONCILIATION_REQUIRED,
          reason);
      PaymentLifecycleEvents.insert(
          dsl, paymentId, PaymentLifecycleEventType.RECONCILIATION_REQUIRED, true, reason);
    }
  }

  public boolean clearVerifiedAwaitingCustomerReconciliation(UUID paymentId) {
    var request = requestStates.lockRequestByPaymentId(paymentId);
    if (request.status() != PaymentRequestStatus.RECONCILING_PROVIDER_STATE) return false;
    var updated =
        dsl.update(PAYMENT)
            .set(PAYMENT.RECONCILIATION_REQUIRED, false)
            .set(PAYMENT.RECONCILIATION_REASON, (String) null)
            .where(PAYMENT.ID.eq(paymentId))
            .and(PAYMENT.STATUS.eq(PaymentStatus.AWAITING_CUSTOMER.name()))
            .and(PAYMENT.INTENT_CREATION_STATE.eq(IntentCreationState.KNOWN.name()))
            .and(PAYMENT.PROVIDER_PAYMENT_ID.isNotNull())
            .and(PAYMENT.RECONCILIATION_REQUIRED)
            .execute();
    if (updated == 1) {
      requestStates.transition(
          request,
          PaymentRequestStatus.WAITING_FOR_CUSTOMER,
          PaymentRequestLifecycleEventType.RECONCILIATION_RESOLVED,
          null);
      PaymentLifecycleEvents.insert(
          dsl,
          paymentId,
          PaymentLifecycleEventType.RECONCILIATION_RESOLVED,
          PaymentStatus.AWAITING_CUSTOMER,
          PaymentStatus.AWAITING_CUSTOMER,
          false);
    }
    return updated == 1;
  }

  public boolean markCreationUncertain(UUID paymentId, String reason) {
    var request = requestStates.lockRequestByPaymentId(paymentId);
    var updated =
        dsl.update(PAYMENT)
            .set(PAYMENT.INTENT_CREATION_STATE, IntentCreationState.UNCERTAIN.name())
            .set(PAYMENT.RECONCILIATION_REQUIRED, true)
            .set(PAYMENT.RECONCILIATION_REASON, reason)
            .where(PAYMENT.ID.eq(paymentId))
            .and(PAYMENT.STATUS.eq(PaymentStatus.REQUESTED.name()))
            .and(PAYMENT.INTENT_CREATION_STATE.eq(IntentCreationState.ATTEMPTING.name()))
            .and(PAYMENT.PROVIDER_PAYMENT_ID.isNull())
            .execute();
    if (updated == 1) {
      requestStates.transition(
          request,
          PaymentRequestStatus.RECONCILING_PROVIDER_STATE,
          PaymentRequestLifecycleEventType.INTENT_CREATION_UNCERTAIN,
          reason);
      PaymentLifecycleEvents.insert(
          dsl, paymentId, PaymentLifecycleEventType.INTENT_CREATION_UNCERTAIN, true, reason);
    }
    return updated == 1;
  }
}
