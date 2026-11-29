package com.theok.kra.app.payment;

import static com.theok.kra.shell.payment.generated.jooq.Tables.PAYMENT;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.stripe.exception.ApiException;
import com.theok.kra.app.testsupport.payment.PaymentWorkflowPersistenceTestSupport;
import com.theok.kra.app.testsupport.payment.PaymentWorkflowStripeFake;
import com.theok.kra.core.payment.domain.PaymentRequestStatus;
import com.theok.kra.core.payment.domain.PaymentStatus;
import com.theok.kra.shell.payment.persistence.lifecycle.PaymentLifecycleEventType;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;

/** Covers ordinary provider-state reconciliation after a known Stripe intent is recorded. */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class PaymentReconciliationIntegrationTest extends PaymentWorkflowPersistenceTestSupport {
  @Test
  void unchangedAwaitingStatusResolvesOrdinaryReconciliation() throws Exception {
    var payment = registerPaymentForTest();
    var stripe = new PaymentWorkflowStripeFake();
    var operations = workflowOperations(stripe.client());
    operations.initialise(payment.paymentRequestId());
    operations.requireReconciliation(payment.paymentRequestId(), "temporary local failure");
    var control = operations.reconcile(payment.paymentRequestId());
    assertFalse(control.reconciliationRequired());
    assertEquals(
        PaymentRequestStatus.WAITING_FOR_CUSTOMER.name(),
        fixture.database().paymentRequestStatus(payment.paymentRequestId()));
    var row =
        fixture
            .jooq()
            .execute(
                dsl ->
                    dsl.select(PAYMENT.RECONCILIATION_REQUIRED, PAYMENT.RECONCILIATION_REASON)
                        .from(PAYMENT)
                        .where(PAYMENT.ID.eq(payment.paymentId()))
                        .fetchSingle());
    assertEquals(false, row.get(PAYMENT.RECONCILIATION_REQUIRED));
    assertNull(row.get(PAYMENT.RECONCILIATION_REASON));
  }

  @Test
  void timerRetriesCancellationAfterTransientStripeFailure() throws Exception {
    var payment = registerPaymentForTest();
    var stripe = new PaymentWorkflowStripeFake();
    var operations = workflowOperations(stripe.client());
    operations.initialise(payment.paymentRequestId());
    var intentId = providerIntentId(payment.paymentId());
    stripe.failNextCancellation();
    fixture.commands().cancel(fixture.paymentOwner(), payment.paymentRequestId());
    assertThrows(
        ApiException.class,
        () -> lifecycleOperations(stripe.client()).reconcileCancellation(payment.paymentId()));
    assertTrue(operations.reconcile(payment.paymentRequestId()).complete());
    assertEquals(1, stripe.cancellationCount());
    assertNotNull(stripe.cancellationRequest(intentId));
    assertEquals(PaymentStatus.CANCELLED.name(), paymentStatus(payment.paymentId()));
  }

  @Test
  void repeatedReconciliationMarkingRetainsOneLifecycleRecord() throws Exception {
    var payment = registerPaymentForTest();
    var stripe = new PaymentWorkflowStripeFake();
    var operations = workflowOperations(stripe.client());
    operations.initialise(payment.paymentRequestId());
    operations.requireReconciliation(payment.paymentRequestId(), "first provider uncertainty");
    operations.requireReconciliation(
        payment.paymentRequestId(), "later retry must not replace the reason");
    assertEquals(
        1,
        fixture
            .database()
            .lifecycleEventCount(
                payment.paymentId(), PaymentLifecycleEventType.RECONCILIATION_REQUIRED));
    assertEquals(
        1,
        fixture
            .database()
            .paymentRequestLifecycleEventCount(
                payment.paymentRequestId(), "RECONCILIATION_REQUIRED"));
    var reason =
        fixture
            .jooq()
            .execute(
                dsl ->
                    dsl.select(PAYMENT.RECONCILIATION_REASON)
                        .from(PAYMENT)
                        .where(PAYMENT.ID.eq(payment.paymentId()))
                        .fetchOne(PAYMENT.RECONCILIATION_REASON));
    assertEquals("first provider uncertainty", reason);
  }

  @Test
  void RequiresCaptureAndUnknownStatusesRetainReconciliation() throws Exception {
    var stripe = new PaymentWorkflowStripeFake();
    for (var status : new String[] {"requires_capture", "future_provider_status"}) {
      var payment = registerPaymentForTest();
      var operations = workflowOperations(stripe.client());
      operations.initialise(payment.paymentRequestId());
      operations.requireReconciliation(
          payment.paymentRequestId(), "temporary provider uncertainty");
      stripe.setStatus(providerIntentId(payment.paymentId()), status);
      assertTrue(operations.reconcile(payment.paymentRequestId()).reconciliationRequired());
      assertEquals(
          PaymentRequestStatus.RECONCILING_PROVIDER_STATE.name(),
          fixture.database().paymentRequestStatus(payment.paymentRequestId()));
    }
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
