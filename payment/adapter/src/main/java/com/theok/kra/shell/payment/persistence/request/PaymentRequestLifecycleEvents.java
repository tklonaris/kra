package com.theok.kra.shell.payment.persistence.request;

import static com.theok.kra.shell.payment.generated.jooq.Tables.PAYMENT_REQUEST_LIFECYCLE_EVENT;

import com.theok.kra.core.payment.domain.PaymentRequestStatus;
import java.util.UUID;
import org.jooq.DSLContext;

/** Appends one immutable request lifecycle fact in the enclosing transaction. */
public final class PaymentRequestLifecycleEvents {
  private PaymentRequestLifecycleEvents() {}

  public static void append(
      DSLContext dsl,
      UUID paymentRequestId,
      PaymentRequestLifecycleEventType eventType,
      PaymentRequestStatus toStatus) {
    append(dsl, paymentRequestId, eventType, null, toStatus.name(), null, null);
  }

  public static void append(
      DSLContext dsl,
      UUID paymentRequestId,
      PaymentRequestLifecycleEventType eventType,
      PaymentRequestStatus fromStatus,
      PaymentRequestStatus toStatus) {
    append(dsl, paymentRequestId, eventType, fromStatus, toStatus, null);
  }

  public static void append(
      DSLContext dsl,
      UUID paymentRequestId,
      PaymentRequestLifecycleEventType eventType,
      PaymentRequestStatus fromStatus,
      PaymentRequestStatus toStatus,
      String reason) {
    append(dsl, paymentRequestId, eventType, fromStatus.name(), toStatus.name(), reason, null);
  }

  public static void appendOperatorRetry(
      DSLContext dsl, UUID paymentRequestId, String reason, String initiatedBySubject) {
    append(
        dsl,
        paymentRequestId,
        PaymentRequestLifecycleEventType.RETRY_REQUESTED,
        null,
        null,
        reason,
        initiatedBySubject);
  }

  private static void append(
      DSLContext dsl,
      UUID paymentRequestId,
      PaymentRequestLifecycleEventType eventType,
      String fromStatus,
      String toStatus,
      String reason,
      String initiatedBySubject) {
    dsl.insertInto(PAYMENT_REQUEST_LIFECYCLE_EVENT)
        .set(PAYMENT_REQUEST_LIFECYCLE_EVENT.ID, UUID.randomUUID())
        .set(PAYMENT_REQUEST_LIFECYCLE_EVENT.PAYMENT_REQUEST_ID, paymentRequestId)
        .set(PAYMENT_REQUEST_LIFECYCLE_EVENT.EVENT_TYPE, eventType.name())
        .set(PAYMENT_REQUEST_LIFECYCLE_EVENT.FROM_STATUS, fromStatus)
        .set(PAYMENT_REQUEST_LIFECYCLE_EVENT.TO_STATUS, toStatus)
        .set(
            PAYMENT_REQUEST_LIFECYCLE_EVENT.REASON,
            reason == null ? null : reason.substring(0, Math.min(512, reason.length())))
        .set(PAYMENT_REQUEST_LIFECYCLE_EVENT.INITIATED_BY_SUBJECT, initiatedBySubject)
        .execute();
  }
}
