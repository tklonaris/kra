package com.theok.kra.app.payment;

import static org.junit.jupiter.api.Assertions.assertEquals;

import com.theok.kra.app.testsupport.payment.PaymentDatabaseFixture.PaymentRequestLifecycleTransition;
import com.theok.kra.app.testsupport.payment.PaymentWorkflowPersistenceTestSupport;
import com.theok.kra.core.payment.domain.PaymentRequestRetryResult;
import com.theok.kra.core.payment.domain.PaymentRequestStatus;
import com.theok.kra.core.payment.domain.PaymentStatus;
import com.theok.kra.shell.payment.commands.CancelPaymentResult;
import com.theok.kra.shell.payment.persistence.coordination.PaymentStatusTransition;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;

/** Covers authorised retry after an operational payment-request failure. */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class PaymentOperationalRetryIntegrationTest extends PaymentWorkflowPersistenceTestSupport {
  @Test
  void retryReentersFailedRequestWithoutChangingSucceededPayment() {
    var payment = registerPaymentWithKnownIntent();
    fixture
        .workflowTransactions()
        .transaction(
            tx -> {
              assertEquals(
                  new PaymentStatusTransition.Updated(),
                  updatePaymentStatus(
                      tx, payment.paymentId(), PaymentStatus.REQUESTED, PaymentStatus.SUCCEEDED));
              return null;
            });
    fixture
        .workflowTransactions()
        .transaction(
            tx -> {
              tx.markOperationalFailure(
                  payment.paymentId(), "Conflicting terminal payment outcome");
              return null;
            });

    assertEquals(PaymentStatus.SUCCEEDED.name(), paymentStatus(payment.paymentId()));
    assertEquals(
        PaymentRequestStatus.FAILED.name(),
        fixture.database().paymentRequestStatus(payment.paymentRequestId()));
    assertEquals(
        new PaymentRequestLifecycleTransition(
            PaymentRequestStatus.COMPLETED.name(),
            PaymentRequestStatus.FAILED.name(),
            "Conflicting terminal payment outcome"),
        fixture
            .database()
            .paymentRequestLifecycleTransition(payment.paymentRequestId(), "OPERATIONAL_FAILURE"));
    assertEquals(
        PaymentRequestRetryResult.ACCEPTED,
        fixture
            .commands()
            .retry(payment.paymentRequestId(), "payment-operator", "reviewed conflict"));
    assertEquals(payment.paymentId(), registerPayment(payment.paymentRequestId()));
    assertEquals(
        PaymentRequestStatus.COMPLETED.name(),
        fixture.database().paymentRequestStatus(payment.paymentRequestId()));
  }

  @Test
  void retryCompletesTerminalPaymentDespiteHistoricalCancellationRequest() {
    var payment = registerPaymentWithKnownIntent();
    assertEquals(
        new CancelPaymentResult.Requested(),
        fixture.commands().cancel(fixture.paymentOwner(), payment.paymentRequestId()));
    fixture
        .workflowTransactions()
        .transaction(
            tx -> {
              updatePaymentStatus(
                  tx, payment.paymentId(), PaymentStatus.REQUESTED, PaymentStatus.SUCCEEDED);
              tx.markOperationalFailure(payment.paymentId(), "post-terminal operational failure");
              return null;
            });
    assertEquals(
        PaymentRequestStatus.FAILED.name(),
        fixture.database().paymentRequestStatus(payment.paymentRequestId()));
    assertEquals(
        PaymentRequestRetryResult.ACCEPTED,
        fixture
            .commands()
            .retry(payment.paymentRequestId(), "payment-operator", "reviewed conflict"));
    assertEquals(payment.paymentId(), registerPayment(payment.paymentRequestId()));
    assertEquals(
        PaymentRequestStatus.COMPLETED.name(),
        fixture.database().paymentRequestStatus(payment.paymentRequestId()));
  }
}
