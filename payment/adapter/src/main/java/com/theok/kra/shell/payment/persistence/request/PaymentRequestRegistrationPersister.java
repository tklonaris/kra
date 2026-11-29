package com.theok.kra.shell.payment.persistence.request;

import static com.theok.kra.shell.payment.generated.jooq.Tables.PAYMENT;
import static com.theok.kra.shell.payment.generated.jooq.Tables.PAYMENT_REQUEST;
import static java.util.Objects.requireNonNull;

import com.theok.kra.core.payment.domain.PaymentRequestStatus;
import com.theok.kra.core.payment.domain.PaymentStatus;
import com.theok.kra.core.payment.domain.TerminalReason;
import com.theok.kra.shell.payment.persistence.lifecycle.PaymentLifecycleEventType;
import com.theok.kra.shell.payment.persistence.lifecycle.PaymentLifecycleEvents;
import java.util.UUID;
import org.jooq.DSLContext;
import org.jooq.impl.DSL;

/** Registers the realised payment once the request-owned saga begins. */
public final class PaymentRequestRegistrationPersister {
  private final DSLContext dsl;
  private final PaymentRequestStatePersister requestStates;

  public PaymentRequestRegistrationPersister(DSLContext dsl) {
    this.dsl = dsl;
    this.requestStates = new PaymentRequestStatePersister(dsl);
  }

  public UUID register(UUID requestId) {
    var request =
        requireNonNull(
            dsl.select(PAYMENT_REQUEST.asterisk())
                .from(PAYMENT_REQUEST)
                .where(PAYMENT_REQUEST.ID.eq(requestId))
                .forUpdate()
                .fetchOne(),
            "Payment request " + requestId + " does not exist");
    var status = PaymentRequestStatus.valueOf(requireNonNull(request.get(PAYMENT_REQUEST.STATUS)));
    var originValue = request.get(PAYMENT_REQUEST.CANCELLATION_ORIGIN);
    var origin = originValue == null ? null : TerminalReason.valueOf(originValue);
    var cancellationRequested = request.get(PAYMENT_REQUEST.CANCELLATION_REQUESTED_AT) != null;
    if (status == PaymentRequestStatus.CANCELLED) return null;
    var existing =
        dsl.select(PAYMENT.ID, PAYMENT.STATUS, PAYMENT.RECONCILIATION_REQUIRED)
            .from(PAYMENT)
            .where(PAYMENT.PAYMENT_REQUEST_ID.eq(requestId))
            .forUpdate()
            .of(PAYMENT)
            .fetchOne();
    if (existing != null) {
      if (status == PaymentRequestStatus.FAILED) {
        requestStates.transition(
            new LockedPaymentRequest(requestId, status, origin),
            status.reenterForPayment(
                PaymentStatus.valueOf(requireNonNull(existing.get(PAYMENT.STATUS))),
                requireNonNull(existing.get(PAYMENT.RECONCILIATION_REQUIRED)),
                cancellationRequested),
            PaymentRequestLifecycleEventType.REENTERED,
            null);
      }
      return requireNonNull(existing.get(PAYMENT.ID));
    }
    if (cancelExpired(requestId, status)) {
      PaymentRequestLifecycleEvents.append(
          dsl,
          requestId,
          PaymentRequestLifecycleEventType.CHECKOUT_EXPIRED,
          status,
          PaymentRequestStatus.CANCELLED,
          TerminalReason.CHECKOUT_EXPIRED.name());
      return null;
    }
    if (!status.allowsPaymentRegistration()) return null;
    status.requireTransitionTo(PaymentRequestStatus.CREATING_PROVIDER_INTENT);
    var paymentId = UUID.randomUUID();
    dsl.insertInto(PAYMENT)
        .set(PAYMENT.ID, paymentId)
        .set(PAYMENT.PAYMENT_REQUEST_ID, requestId)
        .set(PAYMENT.STATUS, PaymentStatus.REQUESTED.name())
        .set(PAYMENT.INTENT_CREATION_STATE, "NOT_STARTED")
        .execute();
    PaymentLifecycleEvents.insert(dsl, paymentId, PaymentLifecycleEventType.PAYMENT_CREATED);
    var updated =
        dsl.update(PAYMENT_REQUEST)
            .set(PAYMENT_REQUEST.STATUS, PaymentRequestStatus.CREATING_PROVIDER_INTENT.name())
            .set(PAYMENT_REQUEST.OPERATIONAL_FAILURE_REASON, (String) null)
            .where(PAYMENT_REQUEST.ID.eq(requestId))
            .and(PAYMENT_REQUEST.STATUS.eq(status.name()))
            .execute();
    if (updated != 1)
      throw new IllegalStateException("Payment request registration transition was not applied");
    PaymentRequestLifecycleEvents.append(
        dsl,
        requestId,
        PaymentRequestLifecycleEventType.REGISTERED,
        status,
        PaymentRequestStatus.CREATING_PROVIDER_INTENT);
    return paymentId;
  }

  private boolean cancelExpired(UUID requestId, PaymentRequestStatus status) {
    if (!status.allowsPaymentRegistration()) return false;
    return dsl.update(PAYMENT_REQUEST)
            .set(PAYMENT_REQUEST.STATUS, PaymentRequestStatus.CANCELLED.name())
            .set(PAYMENT_REQUEST.CANCELLATION_REQUESTED_AT, DSL.currentOffsetDateTime())
            .set(PAYMENT_REQUEST.CANCELLATION_ORIGIN, TerminalReason.CHECKOUT_EXPIRED.name())
            .set(PAYMENT_REQUEST.CANCELLATION_REASON, TerminalReason.CHECKOUT_EXPIRED.name())
            .set(PAYMENT_REQUEST.OPERATIONAL_FAILURE_REASON, (String) null)
            .where(PAYMENT_REQUEST.ID.eq(requestId))
            .and(PAYMENT_REQUEST.STATUS.eq(status.name()))
            .and(PAYMENT_REQUEST.CHECKOUT_DEADLINE_AT.le(DSL.currentOffsetDateTime()))
            .execute()
        == 1;
  }
}
