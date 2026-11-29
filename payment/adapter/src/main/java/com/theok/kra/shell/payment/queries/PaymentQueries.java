package com.theok.kra.shell.payment.queries;

import static com.theok.kra.shell.payment.generated.jooq.Tables.PAYMENT;
import static com.theok.kra.shell.payment.generated.jooq.Tables.PAYMENT_REQUEST;

import com.theok.kra.core.payment.domain.PaymentOwnerId;
import com.theok.kra.core.payment.dto.PaymentRequestSetup;
import com.theok.kra.core.payment.dto.PaymentRequestSnapshot;
import com.theok.kra.platform.database.TransactionalJooqExecutor;
import com.theok.kra.shell.payment.crypto.ClientSecretCipher;
import java.util.UUID;
import org.jooq.impl.DSL;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Component;

@Component
@Profile("payments")
public class PaymentQueries {
  private final TransactionalJooqExecutor jooq;
  private final ClientSecretCipher cipher;

  public PaymentQueries(TransactionalJooqExecutor jooq, ClientSecretCipher cipher) {
    this.jooq = jooq;
    this.cipher = cipher;
  }

  public PaymentRequestSnapshot requestDetails(PaymentOwnerId ownerId, UUID paymentRequestId) {
    return jooq.execute(
        dsl -> {
          var record =
              dsl.select(
                      PAYMENT_REQUEST.ID,
                      PAYMENT_REQUEST.PURCHASE_REFERENCE,
                      PAYMENT_REQUEST.AMOUNT_MINOR,
                      PAYMENT_REQUEST.CURRENCY,
                      PAYMENT_REQUEST.STATUS,
                      PAYMENT.ID,
                      PAYMENT.STATUS,
                      PAYMENT.PROVIDER_PAYMENT_ID,
                      PAYMENT_REQUEST.CHECKOUT_DEADLINE_AT,
                      PAYMENT_REQUEST.PROCESSING_DEADLINE_AT,
                      PAYMENT.TERMINAL_REASON,
                      PAYMENT.RECONCILIATION_REQUIRED)
                  .from(PAYMENT_REQUEST)
                  .leftJoin(PAYMENT)
                  .on(PAYMENT.PAYMENT_REQUEST_ID.eq(PAYMENT_REQUEST.ID))
                  .where(PAYMENT_REQUEST.ID.eq(paymentRequestId))
                  .and(PAYMENT_REQUEST.OWNER_ID.eq(ownerId.value()))
                  .fetchOne();
          return record == null ? null : PaymentQueryMappings.toPaymentRequestSnapshot(record);
        });
  }

  public PaymentRequestSetup requestSetup(PaymentOwnerId ownerId, UUID paymentRequestId) {
    return jooq.execute(
        dsl -> {
          var databaseNow = DSL.currentOffsetDateTime().as("database_now");
          var record =
              dsl.select(
                      PAYMENT.ID,
                      PAYMENT_REQUEST.STATUS,
                      PAYMENT_REQUEST.CHECKOUT_DEADLINE_AT,
                      PAYMENT.STATUS,
                      PAYMENT.CLIENT_SECRET_NONCE,
                      PAYMENT.CLIENT_SECRET_CIPHERTEXT,
                      PAYMENT.CLIENT_SECRET_TAG,
                      databaseNow)
                  .from(PAYMENT_REQUEST)
                  .leftJoin(PAYMENT)
                  .on(PAYMENT.PAYMENT_REQUEST_ID.eq(PAYMENT_REQUEST.ID))
                  .where(PAYMENT_REQUEST.ID.eq(paymentRequestId))
                  .and(PAYMENT_REQUEST.OWNER_ID.eq(ownerId.value()))
                  .fetchOne();
          return record == null
              ? null
              : PaymentQueryMappings.toSetup(record, record.get(databaseNow).toInstant(), cipher);
        });
  }
}
