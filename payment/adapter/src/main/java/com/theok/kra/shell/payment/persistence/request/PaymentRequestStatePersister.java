package com.theok.kra.shell.payment.persistence.request;

import static com.theok.kra.shell.payment.generated.jooq.Tables.PAYMENT;
import static com.theok.kra.shell.payment.generated.jooq.Tables.PAYMENT_REQUEST;
import static java.util.Objects.requireNonNull;

import com.theok.kra.core.payment.domain.PaymentRequestStatus;
import com.theok.kra.core.payment.domain.PaymentStatus;
import com.theok.kra.core.payment.domain.TerminalReason;
import java.util.UUID;
import org.jooq.DSLContext;
import org.jooq.Record;
import org.jooq.impl.DSL;

/** Request-first locking and guarded request lifecycle transitions in one transaction. */
public final class PaymentRequestStatePersister {
  private final DSLContext dsl;

  public PaymentRequestStatePersister(DSLContext dsl) {
    this.dsl = dsl;
  }

  public LockedPaymentRequest findAndLockRequestByPaymentId(UUID paymentId) {
    var row =
        dsl.select(PAYMENT_REQUEST.ID, PAYMENT_REQUEST.STATUS, PAYMENT_REQUEST.CANCELLATION_ORIGIN)
            .from(PAYMENT_REQUEST)
            .join(PAYMENT)
            .on(PAYMENT.PAYMENT_REQUEST_ID.eq(PAYMENT_REQUEST.ID))
            .where(PAYMENT.ID.eq(paymentId))
            .forUpdate()
            .of(PAYMENT_REQUEST)
            .fetchOne();
    return row == null ? null : map(row);
  }

  public LockedPaymentRequest lockRequestByPaymentId(UUID paymentId) {
    return requireNonNull(
        findAndLockRequestByPaymentId(paymentId),
        "Payment " + paymentId + " has no payment request");
  }

  public LockedPaymentRequest lockRequestById(UUID requestId) {
    var row =
        requireNonNull(
            dsl.select(
                    PAYMENT_REQUEST.ID, PAYMENT_REQUEST.STATUS, PAYMENT_REQUEST.CANCELLATION_ORIGIN)
                .from(PAYMENT_REQUEST)
                .where(PAYMENT_REQUEST.ID.eq(requestId))
                .forUpdate()
                .fetchOne(),
            "Payment request " + requestId + " does not exist");
    return map(row);
  }

  public boolean recordCheckoutExpiry(UUID paymentId) {
    var request = lockRequestByPaymentId(paymentId);
    var statusValue =
        requireNonNull(
            dsl.select(PAYMENT.STATUS)
                .from(PAYMENT)
                .where(PAYMENT.ID.eq(paymentId))
                .forUpdate()
                .of(PAYMENT)
                .fetchOne(PAYMENT.STATUS),
            "Payment " + paymentId + " does not exist");
    var paymentStatus = PaymentStatus.valueOf(statusValue);
    if (!request.status().acceptsCancellationRequest()
        || request.cancellationOrigin() != null
        || request.status() == PaymentRequestStatus.RECONCILING_CANCELLATION
        || !paymentStatus.checkoutExpiryApplies()) return false;
    var updated =
        dsl.update(PAYMENT_REQUEST)
            .set(PAYMENT_REQUEST.CANCELLATION_REQUESTED_AT, DSL.currentOffsetDateTime())
            .set(PAYMENT_REQUEST.CANCELLATION_ORIGIN, TerminalReason.CHECKOUT_EXPIRED.name())
            .set(PAYMENT_REQUEST.CANCELLATION_REASON, TerminalReason.CHECKOUT_EXPIRED.name())
            .set(PAYMENT_REQUEST.STATUS, PaymentRequestStatus.RECONCILING_CANCELLATION.name())
            .where(PAYMENT_REQUEST.ID.eq(request.id()))
            .and(PAYMENT_REQUEST.STATUS.eq(request.status().name()))
            .and(PAYMENT_REQUEST.CANCELLATION_REQUESTED_AT.isNull())
            .and(PAYMENT_REQUEST.CHECKOUT_DEADLINE_AT.le(DSL.currentOffsetDateTime()))
            .execute();
    if (updated == 1) {
      PaymentRequestLifecycleEvents.append(
          dsl,
          request.id(),
          PaymentRequestLifecycleEventType.CHECKOUT_EXPIRED,
          request.status(),
          PaymentRequestStatus.RECONCILING_CANCELLATION,
          TerminalReason.CHECKOUT_EXPIRED.name());
    }
    return updated == 1;
  }

  public void transition(
      LockedPaymentRequest request,
      PaymentRequestStatus next,
      PaymentRequestLifecycleEventType eventType,
      String reason) {
    if (request.status() == next) return;
    request.status().requireTransitionTo(next);
    var failure =
        request.status() == PaymentRequestStatus.FAILED
            ? DSL.inline((String) null)
            : PAYMENT_REQUEST.OPERATIONAL_FAILURE_REASON;
    var updated =
        dsl.update(PAYMENT_REQUEST)
            .set(PAYMENT_REQUEST.STATUS, next.name())
            .set(PAYMENT_REQUEST.OPERATIONAL_FAILURE_REASON, failure)
            .where(PAYMENT_REQUEST.ID.eq(request.id()))
            .and(PAYMENT_REQUEST.STATUS.eq(request.status().name()))
            .execute();
    if (updated != 1) throw new IllegalStateException("Payment request transition was not applied");
    PaymentRequestLifecycleEvents.append(
        dsl, request.id(), eventType, request.status(), next, reason);
  }

  public boolean markOperationalFailure(LockedPaymentRequest request, String reason) {
    if (request.status() == PaymentRequestStatus.FAILED) return false;
    request.status().requireTransitionTo(PaymentRequestStatus.FAILED);
    var updated =
        dsl.update(PAYMENT_REQUEST)
            .set(PAYMENT_REQUEST.STATUS, PaymentRequestStatus.FAILED.name())
            .set(
                PAYMENT_REQUEST.OPERATIONAL_FAILURE_REASON,
                reason.substring(0, Math.min(512, reason.length())))
            .where(PAYMENT_REQUEST.ID.eq(request.id()))
            .and(PAYMENT_REQUEST.STATUS.eq(request.status().name()))
            .execute();
    if (updated != 1)
      throw new IllegalStateException(
          "Payment request operational failure transition was not applied");
    PaymentRequestLifecycleEvents.append(
        dsl,
        request.id(),
        PaymentRequestLifecycleEventType.OPERATIONAL_FAILURE,
        request.status(),
        PaymentRequestStatus.FAILED,
        reason);
    return true;
  }

  public boolean markRequestOnlyOperationalFailure(UUID requestId, String reason) {
    var request = lockRequestById(requestId);
    return request.status() != PaymentRequestStatus.CANCELLED
        && request.status() != PaymentRequestStatus.COMPLETED
        && markOperationalFailure(request, reason);
  }

  private LockedPaymentRequest map(Record row) {
    var origin = row.get(PAYMENT_REQUEST.CANCELLATION_ORIGIN);
    return new LockedPaymentRequest(
        requireNonNull(row.get(PAYMENT_REQUEST.ID)),
        PaymentRequestStatus.valueOf(requireNonNull(row.get(PAYMENT_REQUEST.STATUS))),
        origin == null ? null : TerminalReason.valueOf(origin));
  }
}
