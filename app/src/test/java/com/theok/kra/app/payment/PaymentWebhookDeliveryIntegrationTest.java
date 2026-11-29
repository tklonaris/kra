package com.theok.kra.app.payment;

import static com.theok.kra.shell.payment.generated.jooq.Tables.PAYMENT;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import com.theok.kra.app.testsupport.payment.PaymentWebhookTestSupport;
import com.theok.kra.app.testsupport.payment.PaymentWorkflowPersistenceTestSupport;
import com.theok.kra.shell.payment.commands.InvalidStripeWebhook;
import com.theok.kra.shell.payment.persistence.delivery.PaymentConsumerEventStatus;
import com.theok.kra.shell.payment.persistence.delivery.WebhookAcceptance;
import java.time.OffsetDateTime;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;

/** Verifies signed Stripe-event persistence, association, and durable saga hand-off. */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class PaymentWebhookDeliveryIntegrationTest extends PaymentWorkflowPersistenceTestSupport {
  @Test
  void verifiedWebhookPersistsEventAndTransactionalHandoff() {
    var payment = registerPaymentForTest();
    var intentId = markKnownIntent(payment.paymentId());
    var stripeEventId = eventId();
    var body =
        PaymentWebhookTestSupport.paymentIntentBody(stripeEventId, payment.paymentId(), intentId);
    assertEquals(
        WebhookAcceptance.ACCEPTED,
        fixture.webhookCommands().accept(body, PaymentWebhookTestSupport.signature(body)));
    assertEquals(1, fixture.database().providerEventCount(stripeEventId));
    assertEquals(1, fixture.database().outboxCount(payment.paymentId(), "PaymentWebhookReceived"));
    var consumerEvent = fixture.database().webhookConsumerEvent(payment.paymentId());
    assertEquals(stripeEventId, consumerEvent.stripeEventId());
    assertEquals(
        PaymentConsumerEventStatus.PENDING, fixture.eventPersister().receive(consumerEvent));
  }

  @Test
  void signedRedeliveryReenqueuesUnappliedEventAfterDeadLetter() {
    var payment = registerPaymentForTest();
    var intentId = markKnownIntent(payment.paymentId());
    var stripeEventId = eventId();
    var body =
        PaymentWebhookTestSupport.paymentIntentBody(stripeEventId, payment.paymentId(), intentId);
    assertEquals(
        WebhookAcceptance.ACCEPTED,
        fixture.webhookCommands().accept(body, PaymentWebhookTestSupport.signature(body)));
    var handoff = fixture.database().webhookConsumerEvent(payment.paymentId());
    assertEquals(PaymentConsumerEventStatus.PENDING, fixture.eventPersister().receive(handoff));
    fixture.eventPersister().requestDlq(handoff.consumerEventId(), "workflow dispatch failed");
    assertEquals(
        WebhookAcceptance.DUPLICATE,
        fixture.webhookCommands().accept(body, PaymentWebhookTestSupport.signature(body)));
    assertEquals(1, fixture.database().providerEventCount(stripeEventId));
    assertEquals(2, fixture.database().outboxCount(payment.paymentId(), "PaymentWebhookReceived"));
  }

  @Test
  void auditOnlyWebhookIsAssociatedWhenRedeliveryBecomesEligible() {
    var payment = registerPaymentForTest();
    var stripeEventId = eventId();
    var body =
        PaymentWebhookTestSupport.paymentIntentBody(
            stripeEventId, payment.paymentId(), "pi_test_" + UUID.randomUUID());
    assertEquals(
        WebhookAcceptance.AUDIT_ONLY,
        fixture.webhookCommands().accept(body, PaymentWebhookTestSupport.signature(body)));
    assertEquals(1, fixture.database().providerEventCount(stripeEventId));
    assertEquals(0, fixture.database().outboxCount(payment.paymentId(), "PaymentWebhookReceived"));
    fixture
        .jooq()
        .execute(
            dsl ->
                dsl.update(PAYMENT)
                    .set(PAYMENT.INTENT_CREATION_STATE, "ATTEMPTING")
                    .set(PAYMENT.CREATION_OPERATION_ID, UUID.randomUUID())
                    .set(PAYMENT.PROVIDER_IDEMPOTENCY_KEY, "claimed-intent-key")
                    .set(PAYMENT.CREATION_REQUEST_FINGERPRINT, "100:AUD:automatic-card")
                    .set(PAYMENT.CREATION_ATTEMPTED_AT, OffsetDateTime.now())
                    .where(PAYMENT.ID.eq(payment.paymentId()))
                    .execute());
    assertEquals(
        WebhookAcceptance.ACCEPTED,
        fixture.webhookCommands().accept(body, PaymentWebhookTestSupport.signature(body)));
    assertEquals(1, fixture.database().outboxCount(payment.paymentId(), "PaymentWebhookReceived"));
  }

  @Test
  void unknownPaymentReferenceIsRetainedForAudit() {
    var stripeEventId = eventId();
    var body =
        PaymentWebhookTestSupport.paymentIntentBody(
            stripeEventId, UUID.randomUUID(), "pi_test_" + UUID.randomUUID());
    assertEquals(
        WebhookAcceptance.AUDIT_ONLY,
        fixture.webhookCommands().accept(body, PaymentWebhookTestSupport.signature(body)));
    assertEquals(1, fixture.database().providerEventCount(stripeEventId));
  }

  @Test
  void redeliveryRejectsReusedProviderEventIdWithAlteredFacts() {
    var payment = registerPaymentForTest();
    var eventId = eventId();
    var intentId = "pi_test_" + UUID.randomUUID();
    var body = PaymentWebhookTestSupport.paymentIntentBody(eventId, payment.paymentId(), intentId);
    assertEquals(
        WebhookAcceptance.AUDIT_ONLY,
        fixture.webhookCommands().accept(body, PaymentWebhookTestSupport.signature(body)));
    var altered =
        PaymentWebhookTestSupport.paymentIntentBody(
            eventId, payment.paymentId(), intentId, 101, "aud");
    assertThrows(
        IllegalStateException.class,
        () ->
            fixture
                .webhookCommands()
                .accept(altered, PaymentWebhookTestSupport.signature(altered)));
  }

  @Test
  void nonPaymentIntentWebhooksAreIgnored() {
    var payment = registerPaymentForTest();
    var chargeEventId = eventId();
    var chargeBody =
        PaymentWebhookTestSupport.webhookBody(
            chargeEventId, "charge.succeeded", "charge", "ch_test", payment.paymentId());
    var mismatchedEventId = eventId();
    var mismatchedBody =
        PaymentWebhookTestSupport.webhookBody(
            mismatchedEventId,
            "payment_intent.succeeded",
            "charge",
            "ch_test",
            payment.paymentId());
    assertEquals(
        WebhookAcceptance.IGNORED,
        fixture
            .webhookCommands()
            .accept(chargeBody, PaymentWebhookTestSupport.signature(chargeBody)));
    assertEquals(
        WebhookAcceptance.IGNORED,
        fixture
            .webhookCommands()
            .accept(mismatchedBody, PaymentWebhookTestSupport.signature(mismatchedBody)));
    assertEquals(0, fixture.database().providerEventCount(chargeEventId));
    assertEquals(0, fixture.database().providerEventCount(mismatchedEventId));
    assertEquals(0, fixture.database().outboxCount(payment.paymentId(), "PaymentWebhookReceived"));
  }

  @Test
  void malformedWebhookIsRejectedBeforePersistence() {
    var body =
        fixture
            .objectMapper()
            .createObjectNode()
            .put("id", eventId())
            .put("type", "payment_intent.succeeded")
            .put("livemode", false)
            .toString();
    assertThrows(
        InvalidStripeWebhook.class,
        () -> fixture.webhookCommands().accept(body, PaymentWebhookTestSupport.signature(body)));
  }

  private String markKnownIntent(UUID paymentId) {
    var intentId = "pi_test_" + UUID.randomUUID();
    fixture
        .jooq()
        .execute(
            dsl ->
                dsl.update(PAYMENT)
                    .set(PAYMENT.PROVIDER_PAYMENT_ID, intentId)
                    .set(PAYMENT.INTENT_CREATION_STATE, "KNOWN")
                    .set(PAYMENT.CREATION_OPERATION_ID, UUID.randomUUID())
                    .set(PAYMENT.PROVIDER_IDEMPOTENCY_KEY, "known-intent-key")
                    .where(PAYMENT.ID.eq(paymentId))
                    .execute());
    return intentId;
  }

  private static String eventId() {
    return "evt_test_" + UUID.randomUUID();
  }
}
