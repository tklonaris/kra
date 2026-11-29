package com.theok.kra.shell.payment.queries;

import static com.theok.kra.shell.payment.generated.jooq.Tables.PAYMENT;
import static com.theok.kra.shell.payment.generated.jooq.Tables.PAYMENT_REQUEST;
import static java.util.Objects.requireNonNull;

import com.theok.kra.core.payment.domain.PaymentRequestSetupStatus;
import com.theok.kra.core.payment.domain.PaymentRequestSetupStatuses;
import com.theok.kra.core.payment.domain.PaymentRequestStatus;
import com.theok.kra.core.payment.domain.PaymentStatus;
import com.theok.kra.core.payment.domain.TerminalReason;
import com.theok.kra.core.payment.dto.PaymentRequestSetup;
import com.theok.kra.core.payment.dto.PaymentRequestSnapshot;
import com.theok.kra.core.payment.dto.PaymentSnapshot;
import com.theok.kra.shell.payment.crypto.ClientSecretCipher;
import com.theok.kra.shell.payment.crypto.EncryptedClientSecret;
import java.time.Instant;
import org.jooq.Record;

/** Maps payment read records to the public payment projection. */
final class PaymentQueryMappings {
  private PaymentQueryMappings() {}

  static PaymentRequestSnapshot toPaymentRequestSnapshot(Record record) {
    return new PaymentRequestSnapshot(
        requireNonNull(record.get(PAYMENT_REQUEST.ID)),
        requireNonNull(record.get(PAYMENT_REQUEST.PURCHASE_REFERENCE)),
        requireNonNull(record.get(PAYMENT_REQUEST.AMOUNT_MINOR)),
        requireNonNull(record.get(PAYMENT_REQUEST.CURRENCY)).trim(),
        PaymentRequestStatus.valueOf(requireNonNull(record.get(PAYMENT_REQUEST.STATUS))),
        requireNonNull(record.get(PAYMENT_REQUEST.CHECKOUT_DEADLINE_AT)).toInstant(),
        requireNonNull(record.get(PAYMENT_REQUEST.PROCESSING_DEADLINE_AT)).toInstant(),
        toPaymentSnapshot(record));
  }

  static PaymentRequestSetup toSetup(Record record, Instant now, ClientSecretCipher cipher) {
    var paymentId = record.get(PAYMENT.ID);
    var requestStatus =
        PaymentRequestStatus.valueOf(requireNonNull(record.get(PAYMENT_REQUEST.STATUS)));
    if (requestStatus.preventsCheckoutSetup()) {
      return new PaymentRequestSetup(PaymentRequestSetupStatus.UNAVAILABLE);
    }
    var checkoutDeadline =
        requireNonNull(record.get(PAYMENT_REQUEST.CHECKOUT_DEADLINE_AT)).toInstant();
    if (paymentId == null) {
      return new PaymentRequestSetup(
          now.isBefore(checkoutDeadline)
              ? PaymentRequestSetupStatus.PENDING
              : PaymentRequestSetupStatus.EXPIRED);
    }
    var status =
        PaymentRequestSetupStatuses.resolve(
            PaymentStatus.valueOf(requireNonNull(record.get(PAYMENT.STATUS))),
            checkoutDeadline,
            now);
    if (status != PaymentRequestSetupStatus.AVAILABLE) {
      return new PaymentRequestSetup(status);
    }
    var nonce = record.get(PAYMENT.CLIENT_SECRET_NONCE);
    var ciphertext = record.get(PAYMENT.CLIENT_SECRET_CIPHERTEXT);
    var tag = record.get(PAYMENT.CLIENT_SECRET_TAG);
    if (nonce == null || ciphertext == null || tag == null) {
      return new PaymentRequestSetup(PaymentRequestSetupStatus.PENDING);
    }
    return new PaymentRequestSetup(
        status,
        cipher.decrypt(paymentId.toString(), new EncryptedClientSecret(nonce, ciphertext, tag)));
  }

  private static PaymentSnapshot toPaymentSnapshot(Record record) {
    var paymentId = record.get(PAYMENT.ID);
    return paymentId == null
        ? null
        : new PaymentSnapshot(
            paymentId,
            PaymentStatus.valueOf(requireNonNull(record.get(PAYMENT.STATUS))),
            record.get(PAYMENT.PROVIDER_PAYMENT_ID),
            enumOrNull(record.get(PAYMENT.TERMINAL_REASON)),
            requireNonNull(record.get(PAYMENT.RECONCILIATION_REQUIRED)));
  }

  private static TerminalReason enumOrNull(String value) {
    return value == null ? null : TerminalReason.valueOf(value);
  }
}
