package com.theok.kra.shell.payment.persistence.lifecycle;

import static com.theok.kra.shell.payment.generated.jooq.Tables.PAYMENT;
import static com.theok.kra.shell.payment.generated.jooq.Tables.PAYMENT_REQUEST;

import com.theok.kra.core.payment.domain.IntentCreationState;
import com.theok.kra.core.payment.domain.PaymentRequestStatus;
import com.theok.kra.core.payment.domain.PaymentStatus;
import com.theok.kra.core.payment.domain.PaymentStatusChange;
import com.theok.kra.shell.payment.crypto.EncryptedClientSecret;
import com.theok.kra.shell.payment.persistence.coordination.PaymentWorkflowLoader;
import com.theok.kra.shell.payment.persistence.coordination.PaymentWorkflowState;
import com.theok.kra.shell.payment.persistence.request.PaymentRequestLifecycleEventType;
import com.theok.kra.shell.payment.persistence.request.PaymentRequestStatePersister;
import java.util.UUID;
import org.jooq.DSLContext;
import org.jooq.impl.DSL;

/** Transaction-scoped persistence for claiming and recording provider intent creation. */
public final class PaymentIntentCreationPersister {
  private final DSLContext dsl;
  private final PaymentRequestStatePersister requestStates;

  public PaymentIntentCreationPersister(DSLContext dsl) {
    this.dsl = dsl;
    this.requestStates = new PaymentRequestStatePersister(dsl);
  }

  public PaymentWorkflowState loadForIntentCreationForUpdate(UUID paymentId) {
    requestStates.lockRequestByPaymentId(paymentId);
    return new PaymentWorkflowLoader(dsl).load(paymentId);
  }

  public boolean claim(UUID paymentId, UUID operationId, String key, String fingerprint) {
    requestStates.lockRequestByPaymentId(paymentId);
    var updated =
        dsl.update(PAYMENT)
            .set(PAYMENT.INTENT_CREATION_STATE, IntentCreationState.ATTEMPTING.name())
            .set(PAYMENT.CREATION_OPERATION_ID, operationId)
            .set(PAYMENT.PROVIDER_IDEMPOTENCY_KEY, key)
            .set(PAYMENT.CREATION_REQUEST_FINGERPRINT, fingerprint)
            .set(
                PAYMENT.CREATION_ATTEMPTED_AT,
                DSL.coalesce(PAYMENT.CREATION_ATTEMPTED_AT, DSL.currentOffsetDateTime()))
            .where(PAYMENT.ID.eq(paymentId))
            .and(PAYMENT.STATUS.eq(PaymentStatus.REQUESTED.name()))
            .and(
                DSL.exists(
                    dsl.selectOne()
                        .from(PAYMENT_REQUEST)
                        .where(PAYMENT_REQUEST.ID.eq(PAYMENT.PAYMENT_REQUEST_ID))
                        .and(PAYMENT_REQUEST.CANCELLATION_REQUESTED_AT.isNull())
                        .and(PAYMENT_REQUEST.CHECKOUT_DEADLINE_AT.gt(DSL.currentOffsetDateTime()))))
            .and(PAYMENT.PROVIDER_PAYMENT_ID.isNull())
            .execute();
    if (updated == 1)
      PaymentLifecycleEvents.insert(
          dsl, paymentId, PaymentLifecycleEventType.INTENT_CREATION_CLAIMED);
    return updated == 1;
  }

  public boolean persistCreatedIntent(
      UUID paymentId,
      UUID operationId,
      String intentId,
      EncryptedClientSecret envelope,
      PaymentStatusChange change) {
    var request = requestStates.lockRequestByPaymentId(paymentId);
    var updated =
        dsl.update(PAYMENT)
            .set(PAYMENT.PROVIDER_PAYMENT_ID, intentId)
            .set(PAYMENT.INTENT_CREATION_STATE, IntentCreationState.KNOWN.name())
            .set(PAYMENT.STATUS, change.nextStatus().name())
            .set(PAYMENT.CLIENT_SECRET_NONCE, envelope.nonce())
            .set(PAYMENT.CLIENT_SECRET_CIPHERTEXT, envelope.ciphertext())
            .set(PAYMENT.CLIENT_SECRET_TAG, envelope.tag())
            .where(PAYMENT.ID.eq(paymentId))
            .and(PAYMENT.STATUS.eq(change.expectedStatus().name()))
            .and(PAYMENT.INTENT_CREATION_STATE.eq(IntentCreationState.ATTEMPTING.name()))
            .and(PAYMENT.CREATION_OPERATION_ID.eq(operationId))
            .and(PAYMENT.PROVIDER_PAYMENT_ID.isNull())
            .execute();
    if (updated == 1) {
      if (request.status() == PaymentRequestStatus.CREATING_PROVIDER_INTENT) {
        requestStates.transition(
            request,
            PaymentRequestStatus.WAITING_FOR_CUSTOMER,
            PaymentRequestLifecycleEventType.INTENT_CREATED,
            null);
      }
      PaymentLifecycleEvents.insert(
          dsl, paymentId, PaymentLifecycleEventType.INTENT_CREATED, change, false);
    }
    return updated == 1;
  }

  /** Attaches an intent proved by a verified webhook after the create retry window elapsed. */
  public boolean recoverCreatedIntent(
      UUID paymentId, String intentId, EncryptedClientSecret envelope, PaymentStatusChange change) {
    var request = requestStates.lockRequestByPaymentId(paymentId);
    if (!request.status().allowsProviderIntentRecovery()) return false;
    var updated =
        dsl.update(PAYMENT)
            .set(PAYMENT.PROVIDER_PAYMENT_ID, intentId)
            .set(PAYMENT.INTENT_CREATION_STATE, IntentCreationState.KNOWN.name())
            .set(PAYMENT.STATUS, change.nextStatus().name())
            .set(PAYMENT.CLIENT_SECRET_NONCE, envelope.nonce())
            .set(PAYMENT.CLIENT_SECRET_CIPHERTEXT, envelope.ciphertext())
            .set(PAYMENT.CLIENT_SECRET_TAG, envelope.tag())
            .set(PAYMENT.RECONCILIATION_REQUIRED, false)
            .set(PAYMENT.RECONCILIATION_REASON, (String) null)
            .where(PAYMENT.ID.eq(paymentId))
            .and(PAYMENT.STATUS.eq(change.expectedStatus().name()))
            .and(PAYMENT.PROVIDER_PAYMENT_ID.isNull())
            .and(PAYMENT.INTENT_CREATION_STATE.eq(IntentCreationState.UNCERTAIN.name()))
            .and(PAYMENT.RECONCILIATION_REQUIRED)
            .execute();
    if (updated == 1) {
      if (request.status() != PaymentRequestStatus.RECONCILING_CANCELLATION) {
        requestStates.transition(
            request,
            PaymentRequestStatus.WAITING_FOR_CUSTOMER,
            PaymentRequestLifecycleEventType.INTENT_CREATED,
            "recovered from verified provider event");
      }
      PaymentLifecycleEvents.insert(
          dsl,
          paymentId,
          PaymentLifecycleEventType.INTENT_CREATED,
          change,
          false,
          "recovered from verified provider event");
    }
    return updated == 1;
  }
}
