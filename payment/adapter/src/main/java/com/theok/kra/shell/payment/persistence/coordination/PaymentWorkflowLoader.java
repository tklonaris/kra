package com.theok.kra.shell.payment.persistence.coordination;

import static com.theok.kra.shell.payment.generated.jooq.Tables.PAYMENT;
import static com.theok.kra.shell.payment.generated.jooq.Tables.PAYMENT_REQUEST;

import java.time.OffsetDateTime;
import java.util.UUID;
import org.jooq.Condition;
import org.jooq.DSLContext;
import org.jooq.impl.DSL;

/** Transaction-scoped workflow projection loading. */
public final class PaymentWorkflowLoader {
  private final DSLContext dsl;
  private final org.jooq.Field<OffsetDateTime> databaseNow =
      DSL.currentOffsetDateTime().as("database_now");

  public PaymentWorkflowLoader(DSLContext dsl) {
    this.dsl = dsl;
  }

  public PaymentWorkflowState load(UUID paymentId) {
    return load(PAYMENT.ID.eq(paymentId));
  }

  public PaymentWorkflowState loadByRequestId(UUID paymentRequestId) {
    return load(PAYMENT.PAYMENT_REQUEST_ID.eq(paymentRequestId));
  }

  private PaymentWorkflowState load(Condition condition) {
    var record =
        dsl.select(PAYMENT.asterisk(), PAYMENT_REQUEST.asterisk(), databaseNow)
            .from(PAYMENT)
            .join(PAYMENT_REQUEST)
            .on(PAYMENT_REQUEST.ID.eq(PAYMENT.PAYMENT_REQUEST_ID))
            .where(condition)
            .fetchOne();
    return record == null
        ? null
        : PaymentWorkflowMappings.toPaymentWorkflowState(record, databaseNow);
  }
}
