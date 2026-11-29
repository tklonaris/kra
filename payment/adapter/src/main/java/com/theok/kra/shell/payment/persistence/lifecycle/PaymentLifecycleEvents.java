package com.theok.kra.shell.payment.persistence.lifecycle;

import static com.theok.kra.shell.payment.generated.jooq.Tables.PAYMENT_LIFECYCLE_EVENT;

import com.theok.kra.core.payment.domain.PaymentStatus;
import com.theok.kra.core.payment.domain.PaymentStatusChange;
import com.theok.kra.core.payment.domain.TerminalReason;
import java.util.UUID;
import org.jooq.DSLContext;

/** Immutable aggregate history, distinct from provider, consumer-delivery, and outbox records. */
public final class PaymentLifecycleEvents {
  private PaymentLifecycleEvents() {}

  public static void insert(DSLContext dsl, UUID paymentId, PaymentLifecycleEventType eventType) {
    insert(dsl, paymentId, eventType, null, null, null, null, null);
  }

  public static void insert(
      DSLContext dsl,
      UUID paymentId,
      PaymentLifecycleEventType eventType,
      boolean reconciliationRequired,
      String reason) {
    insert(dsl, paymentId, eventType, null, null, null, reconciliationRequired, reason);
  }

  public static void insert(
      DSLContext dsl,
      UUID paymentId,
      PaymentLifecycleEventType eventType,
      PaymentStatusChange change,
      boolean reconciliationRequired) {
    insert(dsl, paymentId, eventType, change, reconciliationRequired, null);
  }

  public static void insert(
      DSLContext dsl,
      UUID paymentId,
      PaymentLifecycleEventType eventType,
      PaymentStatusChange change,
      boolean reconciliationRequired,
      String reason) {
    insert(
        dsl,
        paymentId,
        eventType,
        change.expectedStatus(),
        change.nextStatus(),
        null,
        reconciliationRequired,
        reason);
  }

  public static void insert(
      DSLContext dsl,
      UUID paymentId,
      PaymentLifecycleEventType eventType,
      PaymentStatus fromStatus,
      PaymentStatus toStatus,
      boolean reconciliationRequired) {
    insert(dsl, paymentId, eventType, fromStatus, toStatus, null, reconciliationRequired, null);
  }

  public static void insert(
      DSLContext dsl,
      UUID paymentId,
      PaymentLifecycleEventType eventType,
      PaymentStatus toStatus,
      TerminalReason terminalReason,
      boolean reconciliationRequired) {
    insert(dsl, paymentId, eventType, null, toStatus, terminalReason, reconciliationRequired, null);
  }

  public static void insert(
      DSLContext dsl,
      UUID paymentId,
      PaymentLifecycleEventType eventType,
      PaymentStatusChange change,
      TerminalReason terminalReason,
      boolean reconciliationRequired) {
    insert(
        dsl,
        paymentId,
        eventType,
        change.expectedStatus(),
        change.nextStatus(),
        terminalReason,
        reconciliationRequired,
        null);
  }

  private static void insert(
      DSLContext dsl,
      UUID paymentId,
      PaymentLifecycleEventType eventType,
      PaymentStatus fromStatus,
      PaymentStatus toStatus,
      TerminalReason terminalReason,
      Boolean reconciliationRequired,
      String reason) {
    dsl.insertInto(PAYMENT_LIFECYCLE_EVENT)
        .set(PAYMENT_LIFECYCLE_EVENT.EVENT_ID, UUID.randomUUID())
        .set(PAYMENT_LIFECYCLE_EVENT.PAYMENT_ID, paymentId)
        .set(PAYMENT_LIFECYCLE_EVENT.EVENT_TYPE, eventType.name())
        .set(PAYMENT_LIFECYCLE_EVENT.FROM_STATUS, fromStatus == null ? null : fromStatus.name())
        .set(PAYMENT_LIFECYCLE_EVENT.TO_STATUS, toStatus == null ? null : toStatus.name())
        .set(
            PAYMENT_LIFECYCLE_EVENT.TERMINAL_REASON,
            terminalReason == null ? null : terminalReason.name())
        .set(PAYMENT_LIFECYCLE_EVENT.RECONCILIATION_REQUIRED, reconciliationRequired)
        .set(
            PAYMENT_LIFECYCLE_EVENT.REASON,
            reason == null ? null : reason.substring(0, Math.min(255, reason.length())))
        .execute();
  }
}
