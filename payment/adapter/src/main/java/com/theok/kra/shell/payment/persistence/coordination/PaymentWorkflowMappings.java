package com.theok.kra.shell.payment.persistence.coordination;

import static com.theok.kra.shell.payment.generated.jooq.Tables.PAYMENT;
import static com.theok.kra.shell.payment.generated.jooq.Tables.PAYMENT_REQUEST;
import static java.util.Objects.requireNonNull;

import com.theok.kra.core.payment.domain.IntentCreationState;
import com.theok.kra.core.payment.domain.PaymentStatus;
import com.theok.kra.core.payment.domain.TerminalReason;
import java.time.OffsetDateTime;
import org.jooq.Field;
import org.jooq.Record;

final class PaymentWorkflowMappings {
  private PaymentWorkflowMappings() {}

  static PaymentWorkflowState toPaymentWorkflowState(
      Record record, Field<OffsetDateTime> databaseNow) {
    return new PaymentWorkflowState(
        requireNonNull(record.get(PAYMENT.ID)),
        requireNonNull(record.get(PAYMENT.PAYMENT_REQUEST_ID)),
        requireNonNull(record.get(PAYMENT_REQUEST.AMOUNT_MINOR)),
        requireNonNull(record.get(PAYMENT_REQUEST.CURRENCY)).trim(),
        PaymentStatus.valueOf(requireNonNull(record.get(PAYMENT.STATUS))),
        enumOrNull(record.get(PAYMENT.TERMINAL_REASON), TerminalReason.class),
        record.get(PAYMENT.PROVIDER_PAYMENT_ID),
        requireNonNull(record.get(PAYMENT_REQUEST.CHECKOUT_DEADLINE_AT)).toInstant(),
        requireNonNull(record.get(PAYMENT_REQUEST.PROCESSING_DEADLINE_AT)).toInstant(),
        record.get(PAYMENT_REQUEST.CANCELLATION_REQUESTED_AT) != null,
        enumOrNull(record.get(PAYMENT_REQUEST.CANCELLATION_ORIGIN), TerminalReason.class),
        IntentCreationState.valueOf(requireNonNull(record.get(PAYMENT.INTENT_CREATION_STATE))),
        record.get(PAYMENT.CREATION_OPERATION_ID),
        record.get(PAYMENT.PROVIDER_IDEMPOTENCY_KEY),
        record.get(PAYMENT.CREATION_REQUEST_FINGERPRINT),
        record.get(PAYMENT.CREATION_ATTEMPTED_AT),
        requireNonNull(record.get(PAYMENT.RECONCILIATION_REQUIRED)),
        requireNonNull(record.get(databaseNow)).toInstant());
  }

  private static <E extends Enum<E>> E enumOrNull(String value, Class<E> type) {
    return value == null ? null : Enum.valueOf(type, value);
  }
}
