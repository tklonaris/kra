package com.theok.kra.shell.payment.persistence.request;

import static com.theok.kra.shell.payment.generated.jooq.Tables.PAYMENT;
import static com.theok.kra.shell.payment.generated.jooq.Tables.PAYMENT_REQUEST;
import static java.util.Objects.requireNonNull;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.theok.kra.core.payment.domain.PaymentOwnerId;
import com.theok.kra.core.payment.domain.PaymentRequestStatus;
import com.theok.kra.core.payment.domain.PaymentStatus;
import com.theok.kra.core.payment.domain.TerminalReason;
import com.theok.kra.platform.database.TransactionalJooqExecutor;
import com.theok.kra.shell.payment.persistence.delivery.PaymentEventType;
import com.theok.kra.shell.payment.persistence.delivery.PaymentOutboxAppender;
import java.util.UUID;
import org.jooq.DSLContext;
import org.jooq.impl.DSL;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Component;

/** Request-owned cancellation entry point; provider reconciliation remains saga work. */
@Component
@Profile("payments")
public class PaymentRequestCancellationPersister {
  private final TransactionalJooqExecutor jooq;
  private final ObjectMapper objectMapper;

  public PaymentRequestCancellationPersister(
      TransactionalJooqExecutor jooq, ObjectMapper objectMapper) {
    this.jooq = jooq;
    this.objectMapper = objectMapper;
  }

  public PaymentRequestCancellationStatus requestCancellation(
      PaymentOwnerId ownerId, UUID requestId) {
    return jooq.execute(
        dsl -> {
          var beforeRegistration = cancelBeforeRegistration(dsl, ownerId, requestId);
          if (beforeRegistration != null) {
            PaymentRequestLifecycleEvents.append(
                dsl,
                requestId,
                PaymentRequestLifecycleEventType.CANCELLED,
                beforeRegistration,
                PaymentRequestStatus.CANCELLED,
                TerminalReason.CUSTOMER_CANCELLED.name());
            PaymentOutboxAppender.append(
                dsl, requestId, PaymentEventType.CANCELLATION_REQUESTED, objectMapper);
            return PaymentRequestCancellationStatus.REQUESTED;
          }
          var registered = recordCancellationAfterRegistration(dsl, ownerId, requestId);
          if (registered != null) {
            PaymentRequestLifecycleEvents.append(
                dsl,
                requestId,
                PaymentRequestLifecycleEventType.CANCELLATION_REQUESTED,
                registered.fromStatus(),
                PaymentRequestStatus.RECONCILING_CANCELLATION,
                TerminalReason.CUSTOMER_CANCELLED.name());
            PaymentOutboxAppender.append(
                dsl,
                requestId,
                registered.paymentId(),
                PaymentEventType.CANCELLATION_REQUESTED,
                objectMapper);
            return PaymentRequestCancellationStatus.REQUESTED;
          }
          return cancellationOutcome(dsl, ownerId, requestId);
        });
  }

  private PaymentRequestStatus cancelBeforeRegistration(
      DSLContext dsl, PaymentOwnerId ownerId, UUID requestId) {
    var statusValue =
        dsl.select(PAYMENT_REQUEST.STATUS)
            .from(PAYMENT_REQUEST)
            .where(PAYMENT_REQUEST.ID.eq(requestId))
            .and(PAYMENT_REQUEST.OWNER_ID.eq(ownerId.value()))
            .forUpdate()
            .fetchOne(PAYMENT_REQUEST.STATUS);
    if (statusValue == null) return null;
    var status = PaymentRequestStatus.valueOf(statusValue);
    if (!status.allowsPaymentRegistration()) return null;
    var updated =
        dsl.update(PAYMENT_REQUEST)
            .set(PAYMENT_REQUEST.STATUS, PaymentRequestStatus.CANCELLED.name())
            .set(PAYMENT_REQUEST.CANCELLATION_REQUESTED_AT, DSL.currentOffsetDateTime())
            .set(PAYMENT_REQUEST.CANCELLATION_ORIGIN, TerminalReason.CUSTOMER_CANCELLED.name())
            .set(PAYMENT_REQUEST.CANCELLATION_REASON, TerminalReason.CUSTOMER_CANCELLED.name())
            .set(PAYMENT_REQUEST.OPERATIONAL_FAILURE_REASON, (String) null)
            .where(PAYMENT_REQUEST.ID.eq(requestId))
            .and(PAYMENT_REQUEST.OWNER_ID.eq(ownerId.value()))
            .and(PAYMENT_REQUEST.STATUS.eq(status.name()))
            .and(
                DSL.notExists(
                    dsl.selectOne()
                        .from(PAYMENT)
                        .where(PAYMENT.PAYMENT_REQUEST_ID.eq(PAYMENT_REQUEST.ID))))
            .execute();
    return updated == 1 ? status : null;
  }

  private RegisteredPaymentCancellation recordCancellationAfterRegistration(
      DSLContext dsl, PaymentOwnerId ownerId, UUID requestId) {
    var statusValue =
        dsl.select(PAYMENT_REQUEST.STATUS)
            .from(PAYMENT_REQUEST)
            .where(PAYMENT_REQUEST.ID.eq(requestId))
            .and(PAYMENT_REQUEST.OWNER_ID.eq(ownerId.value()))
            .forUpdate()
            .fetchOne(PAYMENT_REQUEST.STATUS);
    if (statusValue == null) return null;
    var status = PaymentRequestStatus.valueOf(statusValue);
    if (!status.acceptsCancellationRequest()) return null;
    var terminalStatuses = PaymentStatus.terminalStatuses().stream().map(Enum::name).toList();
    var updated =
        dsl.update(PAYMENT_REQUEST)
            .set(PAYMENT_REQUEST.CANCELLATION_REQUESTED_AT, DSL.currentOffsetDateTime())
            .set(PAYMENT_REQUEST.CANCELLATION_ORIGIN, TerminalReason.CUSTOMER_CANCELLED.name())
            .set(PAYMENT_REQUEST.CANCELLATION_REASON, TerminalReason.CUSTOMER_CANCELLED.name())
            .set(PAYMENT_REQUEST.STATUS, PaymentRequestStatus.RECONCILING_CANCELLATION.name())
            .where(PAYMENT_REQUEST.ID.eq(requestId))
            .and(PAYMENT_REQUEST.OWNER_ID.eq(ownerId.value()))
            .and(PAYMENT_REQUEST.STATUS.eq(status.name()))
            .and(PAYMENT_REQUEST.CANCELLATION_REQUESTED_AT.isNull())
            .and(
                DSL.exists(
                    dsl.selectOne()
                        .from(PAYMENT)
                        .where(PAYMENT.PAYMENT_REQUEST_ID.eq(PAYMENT_REQUEST.ID))
                        .and(PAYMENT.STATUS.notIn(terminalStatuses))))
            .execute();
    if (updated != 1) return null;
    var paymentId =
        dsl.select(PAYMENT.ID)
            .from(PAYMENT)
            .where(PAYMENT.PAYMENT_REQUEST_ID.eq(requestId))
            .forUpdate()
            .fetchOne(PAYMENT.ID);
    return new RegisteredPaymentCancellation(
        requireNonNull(paymentId, "A registered payment must remain associated with its request"),
        status);
  }

  private PaymentRequestCancellationStatus cancellationOutcome(
      DSLContext dsl, PaymentOwnerId ownerId, UUID requestId) {
    var row =
        dsl.select(PAYMENT_REQUEST.CANCELLATION_REQUESTED_AT)
            .from(PAYMENT_REQUEST)
            .where(PAYMENT_REQUEST.ID.eq(requestId))
            .and(PAYMENT_REQUEST.OWNER_ID.eq(ownerId.value()))
            .fetchOne();
    if (row == null) return PaymentRequestCancellationStatus.NOT_FOUND;
    return row.get(PAYMENT_REQUEST.CANCELLATION_REQUESTED_AT) != null
        ? PaymentRequestCancellationStatus.ALREADY_REQUESTED
        : PaymentRequestCancellationStatus.TERMINAL;
  }

  private record RegisteredPaymentCancellation(UUID paymentId, PaymentRequestStatus fromStatus) {}
}
