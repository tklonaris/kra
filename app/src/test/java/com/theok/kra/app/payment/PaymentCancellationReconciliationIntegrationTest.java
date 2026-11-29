package com.theok.kra.app.payment;

import static com.theok.kra.shell.payment.generated.jooq.Tables.PAYMENT;
import static com.theok.kra.shell.payment.generated.jooq.Tables.PAYMENT_REQUEST;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.stripe.StripeClient;
import com.stripe.exception.StripeException;
import com.stripe.model.PaymentIntent;
import com.stripe.service.PaymentIntentService;
import com.stripe.service.V1Services;
import com.theok.kra.app.testsupport.payment.PaymentWorkflowPersistenceTestSupport;
import com.theok.kra.app.testsupport.payment.PaymentWorkflowStripeFake;
import com.theok.kra.core.payment.domain.PaymentRequestStatus;
import com.theok.kra.core.payment.domain.PaymentStatus;
import com.theok.kra.core.payment.domain.TerminalReason;
import java.time.OffsetDateTime;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;

/** Covers terminal cancellation whose provider cause cannot initially be corroborated. */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class PaymentCancellationReconciliationIntegrationTest
    extends PaymentWorkflowPersistenceTestSupport {
  @Test
  void inconclusiveVerifiedCancellationRequiresIntervention() throws Exception {
    var payment = registerPaymentForTest();
    var created = new PaymentWorkflowStripeFake();
    workflowOperations(created.client()).initialise(payment.paymentRequestId());
    var intentId = providerIntentId(payment.paymentId());
    markUndeterminedCancellation(payment);
    var control =
        workflowOperations(cancelledIntent(payment.paymentId(), intentId, null))
            .reconcile(payment.paymentRequestId());
    assertTrue(control.complete());
    assertEquals(
        PaymentRequestStatus.FAILED.name(),
        fixture.database().paymentRequestStatus(payment.paymentRequestId()));
    var row = paymentReconciliationRow(payment.paymentId());
    assertEquals(TerminalReason.CAUSE_UNDETERMINED.name(), row.get(PAYMENT.TERMINAL_REASON));
    assertEquals(true, row.get(PAYMENT.RECONCILIATION_REQUIRED));
  }

  @Test
  void verifiedCancellationCauseResolvesTerminalReconciliation() throws Exception {
    var payment = registerPaymentForTest();
    var created = new PaymentWorkflowStripeFake();
    workflowOperations(created.client()).initialise(payment.paymentRequestId());
    var intentId = providerIntentId(payment.paymentId());
    markUndeterminedCancellation(payment);
    var control =
        workflowOperations(cancelledIntent(payment.paymentId(), intentId, "requested_by_customer"))
            .reconcile(payment.paymentRequestId());
    assertTrue(control.complete());
    assertEquals(
        PaymentRequestStatus.COMPLETED.name(),
        fixture.database().paymentRequestStatus(payment.paymentRequestId()));
    var row = paymentReconciliationRow(payment.paymentId());
    assertEquals(TerminalReason.CUSTOMER_CANCELLED.name(), row.get(PAYMENT.TERMINAL_REASON));
    assertEquals(false, row.get(PAYMENT.RECONCILIATION_REQUIRED));
  }

  @Test
  void concurrentResolutionPreventsStaleFailureEscalation() throws Exception {
    var payment = registerPaymentForTest();
    var created = new PaymentWorkflowStripeFake();
    workflowOperations(created.client()).initialise(payment.paymentRequestId());
    markUndeterminedCancellation(payment);
    var resolutionApplied = new CountDownLatch(1);
    var releaseResolution = new CountDownLatch(1);
    var escalationStarted = new CountDownLatch(1);
    try (var executor = Executors.newVirtualThreadPerTaskExecutor()) {
      var resolved =
          executor.submit(
              () ->
                  fixture
                      .workflowTransactions()
                      .transaction(
                          tx -> {
                            var result =
                                tx.resolveUndeterminedCancellation(
                                    payment.paymentId(), TerminalReason.CUSTOMER_CANCELLED);
                            resolutionApplied.countDown();
                            try {
                              if (!releaseResolution.await(5, TimeUnit.SECONDS))
                                throw new IllegalStateException("Resolution not released");
                            } catch (InterruptedException interrupted) {
                              Thread.currentThread().interrupt();
                              throw new IllegalStateException(interrupted);
                            }
                            return result;
                          }));
      assertTrue(resolutionApplied.await(5, TimeUnit.SECONDS));
      var escalated =
          executor.submit(
              () -> {
                escalationStarted.countDown();
                return fixture
                    .workflowTransactions()
                    .transaction(
                        tx ->
                            tx.markOperationalFailureIfUndeterminedCancellation(
                                payment.paymentId(),
                                "Verified Stripe cancellation did not determine its terminal cause"));
              });
      assertTrue(escalationStarted.await(5, TimeUnit.SECONDS));
      releaseResolution.countDown();
      assertTrue(resolved.get(5, TimeUnit.SECONDS));
      assertFalse(escalated.get(5, TimeUnit.SECONDS));
    }
    assertEquals(
        PaymentRequestStatus.COMPLETED.name(),
        fixture.database().paymentRequestStatus(payment.paymentRequestId()));
  }

  private void markUndeterminedCancellation(RegisteredPayment payment) {
    fixture
        .jooq()
        .execute(
            dsl -> {
              dsl.update(PAYMENT)
                  .set(PAYMENT.STATUS, PaymentStatus.CANCELLED.name())
                  .set(PAYMENT.TERMINAL_REASON, TerminalReason.CAUSE_UNDETERMINED.name())
                  .set(PAYMENT.RECONCILIATION_REQUIRED, true)
                  .set(PAYMENT.RECONCILIATION_REASON, "cancellation cause requires reconciliation")
                  .where(PAYMENT.ID.eq(payment.paymentId()))
                  .execute();
              dsl.update(PAYMENT_REQUEST)
                  .set(
                      PAYMENT_REQUEST.STATUS,
                      PaymentRequestStatus.RECONCILING_PROVIDER_STATE.name())
                  .set(PAYMENT_REQUEST.CANCELLATION_REQUESTED_AT, OffsetDateTime.now())
                  .set(
                      PAYMENT_REQUEST.CANCELLATION_ORIGIN, TerminalReason.CUSTOMER_CANCELLED.name())
                  .where(PAYMENT_REQUEST.ID.eq(payment.paymentRequestId()))
                  .execute();
              return null;
            });
  }

  private org.jooq.Record2<String, Boolean> paymentReconciliationRow(UUID paymentId) {
    return fixture
        .jooq()
        .execute(
            dsl ->
                dsl.select(PAYMENT.TERMINAL_REASON, PAYMENT.RECONCILIATION_REQUIRED)
                    .from(PAYMENT)
                    .where(PAYMENT.ID.eq(paymentId))
                    .fetchSingle());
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

  private StripeClient cancelledIntent(UUID paymentId, String intentId, String reason)
      throws StripeException {
    var stripe = mock(StripeClient.class);
    var services = mock(V1Services.class);
    var intents = mock(PaymentIntentService.class);
    when(stripe.v1()).thenReturn(services);
    when(services.paymentIntents()).thenReturn(intents);
    var response = new PaymentIntent();
    response.setId(intentId);
    response.setAmount(100L);
    response.setCurrency("aud");
    response.setMetadata(Map.of("kra_payment_id", paymentId.toString()));
    response.setStatus("canceled");
    response.setCancellationReason(reason);
    when(intents.retrieve(intentId)).thenReturn(response);
    return stripe;
  }
}
