package com.theok.kra.app.payment;

import static com.theok.kra.shell.payment.generated.jooq.Tables.PAYMENT;
import static com.theok.kra.shell.payment.generated.jooq.Tables.PAYMENT_PROVIDER_EVENT;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.stripe.StripeClient;
import com.stripe.exception.ApiException;
import com.stripe.exception.StripeException;
import com.stripe.model.PaymentIntent;
import com.stripe.net.RequestOptions;
import com.stripe.param.PaymentIntentCancelParams;
import com.stripe.service.PaymentIntentService;
import com.stripe.service.V1Services;
import com.theok.kra.app.testsupport.payment.PaymentWebhookTestSupport;
import com.theok.kra.app.testsupport.payment.PaymentWorkflowPersistenceTestSupport;
import com.theok.kra.core.payment.domain.PaymentStatus;
import com.theok.kra.core.payment.domain.TerminalReason;
import com.theok.kra.shell.payment.commands.CancelPaymentResult;
import java.time.OffsetDateTime;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;

/** Covers recovery of an uncertain Stripe creation from a verified webhook. */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class PaymentWebhookRecoveryIntegrationTest extends PaymentWorkflowPersistenceTestSupport {
  @Test
  void activeWebhookRecoversUncertainCreationBeforeApplyingStatus() throws Exception {
    var payment = registerPaymentForTest();
    var intentId = intentId();
    markCreationUncertain(payment.paymentId());
    var webhookEventId = receiveWebhookEvent(payment.paymentId(), intentId);
    var stripe =
        stripeRetrieving(intentId, recoveredIntent(payment.paymentId(), intentId, "succeeded"));
    assertTrue(
        workflowOperations(stripe.client())
            .processWakeUp(payment.paymentRequestId(), webhookEventId)
            .complete());
    var row =
        fixture
            .jooq()
            .execute(
                dsl ->
                    dsl.select(
                            PAYMENT.PROVIDER_PAYMENT_ID,
                            PAYMENT.INTENT_CREATION_STATE,
                            PAYMENT.STATUS,
                            PAYMENT.CLIENT_SECRET_CIPHERTEXT,
                            PAYMENT.RECONCILIATION_REQUIRED)
                        .from(PAYMENT)
                        .where(PAYMENT.ID.eq(payment.paymentId()))
                        .fetchSingle());
    assertEquals(intentId, row.get(PAYMENT.PROVIDER_PAYMENT_ID));
    assertEquals("KNOWN", row.get(PAYMENT.INTENT_CREATION_STATE));
    assertEquals(PaymentStatus.SUCCEEDED.name(), row.get(PAYMENT.STATUS));
    assertNotNull(row.get(PAYMENT.CLIENT_SECRET_CIPHERTEXT));
    assertEquals(false, row.get(PAYMENT.RECONCILIATION_REQUIRED));
    assertEquals(1, fixture.database().outboxCount(payment.paymentId(), "PaymentSucceeded"));
  }

  @Test
  void lateWebhookReconcilesDurableCancellationAfterAttachingIntent() throws Exception {
    var payment = registerPaymentForTest();
    var intentId = intentId();
    markCreationUncertain(payment.paymentId());
    assertEquals(
        new CancelPaymentResult.Requested(),
        fixture.commands().cancel(fixture.paymentOwner(), payment.paymentRequestId()));
    var webhookEventId = receiveWebhookEvent(payment.paymentId(), intentId);
    var stripe =
        stripeRetrieving(
            intentId, recoveredIntent(payment.paymentId(), intentId, "requires_payment_method"));
    var cancelled = recoveredIntent(payment.paymentId(), intentId, "canceled");
    cancelled.setCancellationReason("requested_by_customer");
    when(stripe
            .intents()
            .cancel(eq(intentId), any(PaymentIntentCancelParams.class), any(RequestOptions.class)))
        .thenReturn(cancelled);
    workflowOperations(stripe.client()).processWakeUp(payment.paymentRequestId(), webhookEventId);
    var row =
        fixture
            .jooq()
            .execute(
                dsl ->
                    dsl.select(PAYMENT.STATUS, PAYMENT.TERMINAL_REASON)
                        .from(PAYMENT)
                        .where(PAYMENT.ID.eq(payment.paymentId()))
                        .fetchSingle());
    assertEquals(PaymentStatus.CANCELLED.name(), row.get(PAYMENT.STATUS));
    assertEquals(TerminalReason.CUSTOMER_CANCELLED.name(), row.get(PAYMENT.TERMINAL_REASON));
    verify(stripe.intents())
        .cancel(eq(intentId), any(PaymentIntentCancelParams.class), any(RequestOptions.class));
  }

  @Test
  void timerRecoveryReusesAssociatedWebhookAfterFailedWakeUp() throws Exception {
    var payment = registerPaymentForTest();
    var intentId = intentId();
    markCreationUncertain(payment.paymentId());
    var webhookEventId = receiveWebhookEvent(payment.paymentId(), intentId);
    var stripe =
        stripeRetrieving(
            intentId, recoveredIntent(payment.paymentId(), intentId, "requires_payment_method"));
    when(stripe.intents().retrieve(intentId))
        .thenThrow(new ApiException("temporary retrieval failure", null, null, 500, null))
        .thenReturn(recoveredIntent(payment.paymentId(), intentId, "requires_payment_method"));
    assertThrows(
        ApiException.class,
        () ->
            workflowOperations(stripe.client())
                .processWakeUp(payment.paymentRequestId(), webhookEventId));
    workflowOperations(stripe.client())
        .requireReconciliation(payment.paymentRequestId(), "webhook retrieval exhausted");
    var control = workflowOperations(stripe.client()).reconcile(payment.paymentRequestId());
    assertTrue(!control.reconciliationRequired());
    assertNotNull(eventAppliedAt(payment.paymentId()));
    assertEquals(intentId, providerIntentId(payment.paymentId()));
  }

  @Test
  void timerReconciliationAppliesWebhookAttachedBeforeRefreshFailure() throws Exception {
    var payment = registerPaymentForTest();
    var intentId = intentId();
    markCreationUncertain(payment.paymentId());
    receiveWebhookEvent(payment.paymentId(), intentId);
    var intent = recoveredIntent(payment.paymentId(), intentId, "requires_payment_method");
    var stripe = stripeRetrieving(intentId, intent);
    when(stripe.intents().retrieve(intentId))
        .thenReturn(intent)
        .thenThrow(new ApiException("temporary refresh failure", null, null, 500, null))
        .thenReturn(intent);
    assertThrows(
        ApiException.class,
        () -> workflowOperations(stripe.client()).reconcile(payment.paymentRequestId()));
    workflowOperations(stripe.client())
        .requireReconciliation(payment.paymentRequestId(), "recovered webhook refresh exhausted");
    var control = workflowOperations(stripe.client()).reconcile(payment.paymentRequestId());
    assertTrue(!control.reconciliationRequired());
    assertNotNull(eventAppliedAt(payment.paymentId()));
  }

  private void markCreationUncertain(UUID paymentId) {
    fixture
        .jooq()
        .execute(
            dsl ->
                dsl.update(PAYMENT)
                    .set(PAYMENT.INTENT_CREATION_STATE, "UNCERTAIN")
                    .set(PAYMENT.CREATION_OPERATION_ID, UUID.randomUUID())
                    .set(PAYMENT.PROVIDER_IDEMPOTENCY_KEY, "expired-key")
                    .set(PAYMENT.CREATION_REQUEST_FINGERPRINT, "100:AUD:automatic-card")
                    .set(PAYMENT.CREATION_ATTEMPTED_AT, OffsetDateTime.now())
                    .set(PAYMENT.RECONCILIATION_REQUIRED, true)
                    .set(
                        PAYMENT.RECONCILIATION_REASON,
                        "Stripe creation outcome requires reconciliation")
                    .where(PAYMENT.ID.eq(paymentId))
                    .execute());
  }

  private UUID receiveWebhookEvent(UUID paymentId, String intentId) {
    var body =
        PaymentWebhookTestSupport.paymentIntentBody(
            "evt_test_" + UUID.randomUUID(), paymentId, intentId);
    fixture.webhookCommands().accept(body, PaymentWebhookTestSupport.signature(body));
    var event = fixture.database().webhookConsumerEvent(paymentId);
    fixture.eventPersister().receive(event);
    return event.consumerEventId();
  }

  private OffsetDateTime eventAppliedAt(UUID paymentId) {
    return fixture
        .jooq()
        .execute(
            dsl ->
                dsl.select(PAYMENT_PROVIDER_EVENT.APPLIED_AT)
                    .from(PAYMENT_PROVIDER_EVENT)
                    .where(PAYMENT_PROVIDER_EVENT.PAYMENT_ID.eq(paymentId))
                    .fetchOne(PAYMENT_PROVIDER_EVENT.APPLIED_AT));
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

  private static PaymentIntent recoveredIntent(UUID paymentId, String intentId, String status) {
    var intent = new PaymentIntent();
    intent.setId(intentId);
    intent.setAmount(100L);
    intent.setCurrency("aud");
    intent.setMetadata(Map.of("kra_payment_id", paymentId.toString()));
    intent.setClientSecret(intentId + "_secret_recovered");
    intent.setStatus(status);
    return intent;
  }

  private static StripeMock stripeRetrieving(String intentId, PaymentIntent intent)
      throws StripeException {
    var stripe = mock(StripeClient.class);
    var services = mock(V1Services.class);
    var intents = mock(PaymentIntentService.class);
    when(stripe.v1()).thenReturn(services);
    when(services.paymentIntents()).thenReturn(intents);
    when(intents.retrieve(intentId)).thenReturn(intent);
    return new StripeMock(stripe, intents);
  }

  private static String intentId() {
    return "pi_test_" + UUID.randomUUID();
  }

  private record StripeMock(StripeClient client, PaymentIntentService intents) {}
}
