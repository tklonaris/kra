package com.theok.kra.app.payment;

import static com.theok.kra.shell.payment.generated.jooq.Tables.PAYMENT;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.theok.kra.app.testsupport.payment.PaymentDatabaseFixture.PaymentRequestLifecycleTransition;
import com.theok.kra.app.testsupport.payment.PaymentWorkflowPersistenceTestSupport;
import com.theok.kra.app.testsupport.payment.PaymentWorkflowStripeFake;
import com.theok.kra.core.payment.domain.PaymentRequestStatus;
import com.theok.kra.core.payment.domain.PaymentStatus;
import com.theok.kra.shell.payment.persistence.coordination.PaymentStatusTransition;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;

/** Verifies immutable checkout and processing deadlines through durable payment state. */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class PaymentCheckoutExpiryIntegrationTest extends PaymentWorkflowPersistenceTestSupport {
  @Test
  void expiryBeforeRegistrationCancelsRequestWithoutPayment() {
    var request = acceptPaymentRequest();
    fixture.database().elapseCheckoutDeadline(request.paymentRequestId());
    var paymentId =
        fixture
            .workflowTransactions()
            .transaction(tx -> tx.registerPayment(request.paymentRequestId()));
    assertNull(paymentId);
    assertEquals(0, fixture.database().paymentCount(request.paymentRequestId()));
    assertEquals(
        PaymentRequestStatus.CANCELLED.name(),
        fixture.database().paymentRequestStatus(request.paymentRequestId()));
    assertEquals(
        new PaymentRequestLifecycleTransition(
            PaymentRequestStatus.ACCEPTED.name(),
            PaymentRequestStatus.CANCELLED.name(),
            "CHECKOUT_EXPIRED"),
        fixture
            .database()
            .paymentRequestLifecycleTransition(request.paymentRequestId(), "CHECKOUT_EXPIRED"));
  }

  @Test
  void expiryPreventsRegistrationAfterRequestOnlyFailure() throws Exception {
    var request = acceptPaymentRequest();
    workflowOperations(new PaymentWorkflowStripeFake().client())
        .markOperationalFailure(request.paymentRequestId(), "registration exhausted retries");
    fixture.database().elapseCheckoutDeadline(request.paymentRequestId());
    var paymentId =
        fixture
            .workflowTransactions()
            .transaction(tx -> tx.registerPayment(request.paymentRequestId()));
    assertNull(paymentId);
    assertEquals(0, fixture.database().paymentCount(request.paymentRequestId()));
    assertEquals(
        PaymentRequestStatus.CANCELLED.name(),
        fixture.database().paymentRequestStatus(request.paymentRequestId()));
    assertEquals(
        new PaymentRequestLifecycleTransition(
            PaymentRequestStatus.FAILED.name(),
            PaymentRequestStatus.CANCELLED.name(),
            "CHECKOUT_EXPIRED"),
        fixture
            .database()
            .paymentRequestLifecycleTransition(request.paymentRequestId(), "CHECKOUT_EXPIRED"));
  }

  @Test
  void expiryCancelsRegisteredPaymentBeforeProviderCreation() throws Exception {
    var payment = registerPaymentForTest();
    fixture.database().elapseCheckoutDeadline(payment.paymentRequestId());
    var state =
        workflowOperations(new PaymentWorkflowStripeFake().client())
            .expire(payment.paymentRequestId());
    assertTrue(state.complete());
    assertEquals(PaymentStatus.CANCELLED.name(), paymentStatus(payment.paymentId()));
    assertEquals(
        PaymentRequestStatus.COMPLETED.name(),
        fixture.database().paymentRequestStatus(payment.paymentRequestId()));
  }

  @Test
  void expiryReconcilesUnrecordedProviderCreation() throws Exception {
    var payment = registerPaymentForTest();
    fixture.database().claimProviderIntentCreation(payment.paymentId());
    fixture.database().elapseCheckoutDeadline(payment.paymentRequestId());
    var operations = workflowOperations(new PaymentWorkflowStripeFake().client());
    var state = operations.expire(payment.paymentRequestId());
    assertFalse(state.complete());
    assertTrue(state.reconciliationRequired());
    assertEquals(PaymentStatus.REQUESTED.name(), paymentStatus(payment.paymentId()));
    assertEquals(
        PaymentRequestStatus.RECONCILING_PROVIDER_STATE.name(),
        fixture.database().paymentRequestStatus(payment.paymentRequestId()));
    var uncertain = operations.expire(payment.paymentRequestId());
    assertFalse(uncertain.complete());
    assertTrue(uncertain.reconciliationRequired());
  }

  @Test
  void expiryCancelsKnownProviderIntentThroughReconciliation() throws Exception {
    var payment = registerPaymentForTest();
    var stripe = new PaymentWorkflowStripeFake();
    var operations = workflowOperations(stripe.client());
    operations.initialise(payment.paymentRequestId());
    fixture.database().elapseCheckoutDeadline(payment.paymentRequestId());
    var state = operations.expire(payment.paymentRequestId());
    assertTrue(state.complete());
    assertEquals(1, stripe.cancellationCount());
    assertEquals(PaymentStatus.CANCELLED.name(), paymentStatus(payment.paymentId()));
    assertEquals(
        PaymentRequestStatus.COMPLETED.name(),
        fixture.database().paymentRequestStatus(payment.paymentRequestId()));
  }

  @Test
  void processingContinuesPastCheckoutUntilProcessingDeadline() throws Exception {
    var payment = registerPaymentForTest();
    var stripe = new PaymentWorkflowStripeFake();
    var operations = workflowOperations(stripe.client());
    operations.initialise(payment.paymentRequestId());
    fixture
        .workflowTransactions()
        .transaction(
            tx -> {
              assertEquals(
                  new PaymentStatusTransition.Updated(),
                  updatePaymentStatus(
                      tx,
                      payment.paymentId(),
                      PaymentStatus.AWAITING_CUSTOMER,
                      PaymentStatus.PROCESSING));
              return null;
            });
    fixture.database().elapseCheckoutDeadline(payment.paymentRequestId());
    var checkoutState = operations.initialise(payment.paymentRequestId());
    assertTrue(checkoutState.awaitingProcessingOutcome());
    assertEquals(0, stripe.cancellationCount());
    assertEquals(PaymentStatus.PROCESSING.name(), paymentStatus(payment.paymentId()));
    fixture.database().elapseProcessingDeadline(payment.paymentRequestId());
    var deadlineState = operations.expireProcessingDeadline(payment.paymentRequestId());
    assertFalse(deadlineState.complete());
    assertTrue(deadlineState.reconciliationRequired());
    assertEquals(PaymentStatus.PROCESSING.name(), paymentStatus(payment.paymentId()));
  }

  @Test
  void processingProviderRefreshAfterCheckoutDoesNotCancel() throws Exception {
    var payment = registerPaymentForTest();
    var stripe = new PaymentWorkflowStripeFake();
    workflowOperations(stripe.client()).initialise(payment.paymentRequestId());
    stripe.markProcessing(providerIntentId(payment.paymentId()));
    fixture.database().elapseCheckoutDeadline(payment.paymentRequestId());
    var state =
        lifecycleOperations(stripe.client()).refreshIntentStatus(payment.paymentId(), (UUID) null);
    assertTrue(state.awaitingProcessingOutcome());
    assertEquals(0, stripe.cancellationCount());
    assertEquals(PaymentStatus.PROCESSING.name(), paymentStatus(payment.paymentId()));
    assertEquals(
        PaymentRequestStatus.WAITING_FOR_PROCESSING_OUTCOME.name(),
        fixture.database().paymentRequestStatus(payment.paymentRequestId()));
  }

  @Test
  void normalProviderRefreshRejectsMismatchedCommercialTerms() throws Exception {
    var payment = registerPaymentForTest();
    var stripe = new PaymentWorkflowStripeFake();
    workflowOperations(stripe.client()).initialise(payment.paymentRequestId());
    stripe.setAmount(providerIntentId(payment.paymentId()), 101);
    assertThrows(
        IllegalStateException.class,
        () ->
            lifecycleOperations(stripe.client())
                .refreshIntentStatus(payment.paymentId(), (UUID) null));
    assertEquals(PaymentStatus.AWAITING_CUSTOMER.name(), paymentStatus(payment.paymentId()));
  }

  private String providerIntentId(UUID paymentId) {
    return fixture
        .jooq()
        .execute(
            dsl ->
                dsl.select(PAYMENT.PROVIDER_PAYMENT_ID)
                    .from(PAYMENT)
                    .where(PAYMENT.ID.eq(paymentId))
                    .fetchOne(PAYMENT.PROVIDER_PAYMENT_ID));
  }
}
