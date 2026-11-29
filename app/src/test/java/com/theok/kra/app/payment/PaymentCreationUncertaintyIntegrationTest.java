package com.theok.kra.app.payment;

import static com.theok.kra.shell.payment.generated.jooq.Tables.PAYMENT;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.stripe.StripeClient;
import com.stripe.exception.ApiException;
import com.stripe.exception.StripeException;
import com.stripe.net.RequestOptions;
import com.stripe.param.PaymentIntentCreateParams;
import com.stripe.service.PaymentIntentService;
import com.stripe.service.V1Services;
import com.theok.kra.app.testsupport.payment.PaymentWorkflowPersistenceTestSupport;
import com.theok.kra.app.testsupport.payment.PaymentWorkflowStripeFake;
import com.theok.kra.core.payment.domain.PaymentRequestStatus;
import com.theok.kra.core.payment.domain.PaymentStatus;
import com.theok.kra.shell.payment.workflow.operations.PaymentCreationRequiresReconciliation;
import com.theok.kra.shell.payment.workflow.temporal.PaymentWorkflowActivitiesImpl;
import java.time.OffsetDateTime;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;

/** Covers Stripe creation whose result is unknown after the create request. */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class PaymentCreationUncertaintyIntegrationTest extends PaymentWorkflowPersistenceTestSupport {
  @Test
  void timerReconciliationReinitialisesAcceptedRequestWithoutPayment() throws Exception {
    var request = acceptPaymentRequest();
    var stripe = new PaymentWorkflowStripeFake();
    var control = workflowOperations(stripe.client()).reconcile(request.paymentRequestId());
    assertFalse(control.complete());
    assertEquals(1, stripe.createCount());
    assertEquals(
        PaymentRequestStatus.WAITING_FOR_CUSTOMER.name(),
        fixture.database().paymentRequestStatus(request.paymentRequestId()));
  }

  @Test
  void cancellationRacingSuccessfulCreationRetainsReturnedIntent() throws Exception {
    var payment = registerPaymentForTest();
    var stripe =
        new PaymentWorkflowStripeFake(
            ignored ->
                fixture.commands().cancel(fixture.paymentOwner(), payment.paymentRequestId()));
    var state = workflowOperations(stripe.client()).initialise(payment.paymentRequestId());
    assertTrue(state.complete());
    assertEquals(1, stripe.createCount());
    assertEquals(1, stripe.cancellationCount());
    assertNotNull(providerIntentId(payment.paymentId()));
    assertEquals(PaymentStatus.CANCELLED.name(), paymentStatus(payment.paymentId()));
    assertEquals(
        PaymentRequestStatus.COMPLETED.name(),
        fixture.database().paymentRequestStatus(payment.paymentRequestId()));
  }

  @Test
  void lostStripeResponseIsMarkedUncertainWithoutRetryCreate() throws StripeException {
    var payment = registerPaymentForTest();
    var stripe = mock(StripeClient.class);
    var services = mock(V1Services.class);
    var intents = mock(PaymentIntentService.class);
    when(stripe.v1()).thenReturn(services);
    when(services.paymentIntents()).thenReturn(intents);
    when(intents.create(any(PaymentIntentCreateParams.class), any(RequestOptions.class)))
        .thenThrow(new ApiException("response lost", null, null, 500, null));
    assertThrows(
        PaymentCreationRequiresReconciliation.class,
        () -> workflowOperations(stripe).initialise(payment.paymentRequestId()));
    var row = creationRow(payment.paymentId());
    assertEquals("UNCERTAIN", row.get(PAYMENT.INTENT_CREATION_STATE));
    assertEquals(true, row.get(PAYMENT.RECONCILIATION_REQUIRED));
    assertEquals(
        "Stripe create failed before its outcome was known",
        row.get(PAYMENT.RECONCILIATION_REASON));
    verify(intents, times(1))
        .create(any(PaymentIntentCreateParams.class), any(RequestOptions.class));
  }

  @Test
  void uncertainCreationActivityRemainsOpenForVerifiedWebhookRecovery() throws Exception {
    var payment = registerPaymentForTest();
    markAttempting(payment.paymentId(), "stale-key", OffsetDateTime.now().minusHours(24));
    var stripe = mock(StripeClient.class);
    var snapshot =
        new PaymentWorkflowActivitiesImpl(workflowOperations(stripe), 1)
            .initialise(payment.paymentRequestId());
    var row = creationRow(payment.paymentId());
    assertFalse(snapshot.complete());
    assertFalse(snapshot.awaitingProcessingOutcome());
    assertTrue(snapshot.reconciliationRequired());
    assertEquals("UNCERTAIN", row.get(PAYMENT.INTENT_CREATION_STATE));
    assertEquals(true, row.get(PAYMENT.RECONCILIATION_REQUIRED));
    assertEquals(
        "Stripe creation outcome requires reconciliation", row.get(PAYMENT.RECONCILIATION_REASON));
    verifyNoInteractions(stripe);
  }

  @Test
  void workflowReconciliationPromotesInFlightCreationToUncertain() {
    var payment = registerPaymentForTest();
    markAttempting(payment.paymentId(), "in-flight-key", OffsetDateTime.now());
    workflowOperations(mock(StripeClient.class))
        .requireReconciliation(
            payment.paymentRequestId(), "local persistence failed after Stripe creation");
    var row = creationRow(payment.paymentId());
    assertEquals("UNCERTAIN", row.get(PAYMENT.INTENT_CREATION_STATE));
    assertEquals(true, row.get(PAYMENT.RECONCILIATION_REQUIRED));
    assertEquals(
        "local persistence failed after Stripe creation", row.get(PAYMENT.RECONCILIATION_REASON));
  }

  @Test
  void retryingCreationClaimRetainsOriginalIdempotencyWindow() {
    var payment = registerPaymentForTest();
    var operationId = UUID.randomUUID();
    var firstAttemptedAt = OffsetDateTime.now().minusHours(1).withNano(0);
    fixture
        .jooq()
        .execute(
            dsl ->
                dsl.update(PAYMENT)
                    .set(PAYMENT.INTENT_CREATION_STATE, "ATTEMPTING")
                    .set(PAYMENT.CREATION_OPERATION_ID, operationId)
                    .set(PAYMENT.PROVIDER_IDEMPOTENCY_KEY, "stable-idempotency-key")
                    .set(PAYMENT.CREATION_REQUEST_FINGERPRINT, "100:AUD:automatic-card")
                    .set(PAYMENT.CREATION_ATTEMPTED_AT, firstAttemptedAt)
                    .where(PAYMENT.ID.eq(payment.paymentId()))
                    .execute());
    fixture
        .workflowTransactions()
        .transaction(
            tx -> {
              assertTrue(
                  tx.claimIntentCreation(
                      payment.paymentId(),
                      operationId,
                      "stable-idempotency-key",
                      "100:AUD:automatic-card"));
              return null;
            });
    var attemptedAt =
        fixture
            .jooq()
            .execute(
                dsl ->
                    dsl.select(PAYMENT.CREATION_ATTEMPTED_AT)
                        .from(PAYMENT)
                        .where(PAYMENT.ID.eq(payment.paymentId()))
                        .fetchOne(PAYMENT.CREATION_ATTEMPTED_AT));
    assertEquals(firstAttemptedAt.toInstant(), attemptedAt.toInstant());
  }

  private void markAttempting(UUID paymentId, String key, OffsetDateTime attemptedAt) {
    fixture
        .jooq()
        .execute(
            dsl ->
                dsl.update(PAYMENT)
                    .set(PAYMENT.INTENT_CREATION_STATE, "ATTEMPTING")
                    .set(PAYMENT.CREATION_OPERATION_ID, UUID.randomUUID())
                    .set(PAYMENT.PROVIDER_IDEMPOTENCY_KEY, key)
                    .set(PAYMENT.CREATION_REQUEST_FINGERPRINT, "100:AUD:automatic-card")
                    .set(PAYMENT.CREATION_ATTEMPTED_AT, attemptedAt)
                    .where(PAYMENT.ID.eq(paymentId))
                    .execute());
  }

  private org.jooq.Record3<String, Boolean, String> creationRow(UUID paymentId) {
    return fixture
        .jooq()
        .execute(
            dsl ->
                dsl.select(
                        PAYMENT.INTENT_CREATION_STATE,
                        PAYMENT.RECONCILIATION_REQUIRED,
                        PAYMENT.RECONCILIATION_REASON)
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
}
