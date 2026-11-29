package com.theok.kra.app.testsupport.payment;

import static com.theok.kra.shell.payment.generated.jooq.Tables.PAYMENT;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;

import com.theok.kra.core.payment.domain.PaymentStatus;
import com.theok.kra.core.payment.domain.PaymentStatusDecision;
import com.theok.kra.core.payment.domain.PaymentStatusTransitions;
import com.theok.kra.core.payment.domain.PaymentStatusUpdate;
import com.theok.kra.core.payment.domain.TerminalReason;
import com.theok.kra.shell.payment.persistence.coordination.PaymentStatusTransition;
import com.theok.kra.shell.payment.persistence.coordination.PaymentWorkflowPersistence;
import java.util.UUID;

/** Shared payment-row setup and status-transition operations for persistence integration tests. */
public abstract class PaymentWorkflowPersistenceTestSupport
    extends PaymentApplicationIntegrationTestSupport {
  protected String paymentStatus(UUID paymentId) {
    return fixture
        .jooq()
        .execute(
            dsl ->
                dsl.select(PAYMENT.STATUS)
                    .from(PAYMENT)
                    .where(PAYMENT.ID.eq(paymentId))
                    .fetchOne(PAYMENT.STATUS));
  }

  protected RegisteredPayment registerPaymentWithKnownIntent() {
    var accepted = acceptPaymentRequest();
    var paymentId = registerPayment(accepted.paymentRequestId());
    fixture
        .jooq()
        .execute(
            dsl ->
                dsl.update(PAYMENT)
                    .set(PAYMENT.PROVIDER_PAYMENT_ID, "pi_test_" + UUID.randomUUID())
                    .set(PAYMENT.INTENT_CREATION_STATE, "KNOWN")
                    .set(PAYMENT.CREATION_OPERATION_ID, UUID.randomUUID())
                    .set(PAYMENT.PROVIDER_IDEMPOTENCY_KEY, "known-intent-key")
                    .where(PAYMENT.ID.eq(paymentId))
                    .execute());
    return new RegisteredPayment(accepted.paymentRequestId(), paymentId);
  }

  protected PaymentStatusTransition updatePaymentStatus(
      PaymentWorkflowPersistence tx, UUID paymentId, PaymentStatus current, PaymentStatus next) {
    return updatePaymentStatus(tx, paymentId, current, next, null);
  }

  protected PaymentStatusTransition updatePaymentStatus(
      PaymentWorkflowPersistence tx,
      UUID paymentId,
      PaymentStatus current,
      PaymentStatus next,
      TerminalReason reason) {
    var decision =
        PaymentStatusTransitions.providerStatus(current, PaymentStatusUpdate.valueOf(next.name()));
    var change = assertInstanceOf(PaymentStatusDecision.Change.class, decision).statusChange();
    return tx.applyPaymentStatusChange(paymentId, change, reason);
  }
}
