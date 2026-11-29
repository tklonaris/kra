package com.theok.kra.app.payment;

import static com.theok.kra.shell.payment.generated.jooq.Tables.PAYMENT;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.stripe.StripeClient;
import com.stripe.exception.StripeException;
import com.stripe.model.PaymentIntent;
import com.stripe.net.RequestOptions;
import com.stripe.param.PaymentIntentCreateParams;
import com.stripe.service.PaymentIntentService;
import com.stripe.service.V1Services;
import com.theok.kra.app.testsupport.payment.PaymentWebhookTestSupport;
import com.theok.kra.app.testsupport.payment.PaymentWorkflowPersistenceTestSupport;
import com.theok.kra.shell.payment.persistence.delivery.PaymentConsumerEvent;
import com.theok.kra.shell.payment.persistence.delivery.PaymentConsumerEventStatus;
import com.theok.kra.shell.payment.persistence.delivery.PaymentEventType;
import com.theok.kra.shell.payment.persistence.delivery.WebhookAcceptance;
import java.time.OffsetDateTime;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;

/** Covers durable webhook association and replacement hand-offs during uncertain creation. */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class PaymentWebhookHandoffRecoveryIntegrationTest extends PaymentWorkflowPersistenceTestSupport {
  @Test
  void lateRecoveryRequiresStripeEventForSamePayment() {
    var payment = registerPaymentForTest();
    var otherPayment = registerPaymentForTest();
    markCreation(payment.paymentId(), "UNCERTAIN");
    markCreation(otherPayment.paymentId(), "UNCERTAIN");
    var stripeEventId = "evt_test_" + UUID.randomUUID();
    var body =
        PaymentWebhookTestSupport.paymentIntentBody(
            stripeEventId, otherPayment.paymentId(), "pi_test_" + UUID.randomUUID());
    assertEquals(
        WebhookAcceptance.ACCEPTED,
        fixture.webhookCommands().accept(body, PaymentWebhookTestSupport.signature(body)));
    var delivery =
        new PaymentConsumerEvent(
            UUID.randomUUID(),
            payment.paymentRequestId(),
            null,
            PaymentEventType.WEBHOOK_RECEIVED,
            stripeEventId);
    assertThrows(Exception.class, () -> fixture.eventPersister().receive(delivery));
    assertNull(fixture.eventPersister().load(delivery.consumerEventId()));
  }

  @Test
  void uncertaintyRehandsOffEventConsumedDuringCreation() throws StripeException {
    var payment = registerPaymentForTest();
    markCreation(payment.paymentId(), "ATTEMPTING");
    var stripeEventId = "evt_test_" + UUID.randomUUID();
    var body =
        PaymentWebhookTestSupport.paymentIntentBody(
            stripeEventId, payment.paymentId(), "pi_test_" + UUID.randomUUID());
    assertEquals(
        WebhookAcceptance.ACCEPTED,
        fixture.webhookCommands().accept(body, PaymentWebhookTestSupport.signature(body)));
    var delivery = fixture.database().webhookConsumerEvent(payment.paymentId());
    assertEquals(PaymentConsumerEventStatus.PENDING, fixture.eventPersister().receive(delivery));
    var stripe = mock(StripeClient.class);
    workflowOperations(stripe)
        .processWakeUp(payment.paymentRequestId(), delivery.consumerEventId());
    fixture.eventPersister().accepted(delivery.consumerEventId());
    workflowOperations(stripe)
        .requireReconciliation(payment.paymentRequestId(), "local intent persistence failed");
    assertEquals(2, fixture.database().outboxCount(payment.paymentId(), "PaymentWebhookReceived"));
    verifyNoInteractions(stripe);
  }

  @Test
  void successfulIntentPersistenceRehandsOffEventConsumedDuringCreation() throws StripeException {
    var payment = registerPaymentForTest();
    markCreation(payment.paymentId(), "ATTEMPTING");
    var intentId = "pi_test_" + UUID.randomUUID();
    var stripeEventId = "evt_test_" + UUID.randomUUID();
    var body =
        PaymentWebhookTestSupport.paymentIntentBody(stripeEventId, payment.paymentId(), intentId);
    assertEquals(
        WebhookAcceptance.ACCEPTED,
        fixture.webhookCommands().accept(body, PaymentWebhookTestSupport.signature(body)));
    var delivery = fixture.database().webhookConsumerEvent(payment.paymentId());
    assertEquals(PaymentConsumerEventStatus.PENDING, fixture.eventPersister().receive(delivery));
    var stripe = mock(StripeClient.class);
    var services = mock(V1Services.class);
    var intents = mock(PaymentIntentService.class);
    when(stripe.v1()).thenReturn(services);
    when(services.paymentIntents()).thenReturn(intents);
    var response = new PaymentIntent();
    response.setId(intentId);
    response.setClientSecret(intentId + "_secret_created");
    response.setAmount(100L);
    response.setCurrency("aud");
    response.setMetadata(Map.of("kra_payment_id", payment.paymentId().toString()));
    when(intents.create(any(PaymentIntentCreateParams.class), any(RequestOptions.class)))
        .thenReturn(response);

    workflowOperations(stripe)
        .processWakeUp(payment.paymentRequestId(), delivery.consumerEventId());
    fixture.eventPersister().accepted(delivery.consumerEventId());
    workflowOperations(stripe).initialise(payment.paymentRequestId());
    assertEquals(2, fixture.database().outboxCount(payment.paymentId(), "PaymentWebhookReceived"));
  }

  private void markCreation(UUID paymentId, String state) {
    fixture
        .jooq()
        .execute(
            dsl ->
                dsl.update(PAYMENT)
                    .set(PAYMENT.INTENT_CREATION_STATE, state)
                    .set(PAYMENT.CREATION_OPERATION_ID, UUID.randomUUID())
                    .set(
                        PAYMENT.PROVIDER_IDEMPOTENCY_KEY,
                        state.equals("UNCERTAIN") ? "expired-key" : "in-flight-key")
                    .set(PAYMENT.CREATION_REQUEST_FINGERPRINT, "100:AUD:automatic-card")
                    .set(PAYMENT.CREATION_ATTEMPTED_AT, OffsetDateTime.now())
                    .set(PAYMENT.RECONCILIATION_REQUIRED, state.equals("UNCERTAIN"))
                    .set(
                        PAYMENT.RECONCILIATION_REASON,
                        state.equals("UNCERTAIN")
                            ? "Stripe creation outcome requires reconciliation"
                            : null)
                    .where(PAYMENT.ID.eq(paymentId))
                    .execute());
  }
}
