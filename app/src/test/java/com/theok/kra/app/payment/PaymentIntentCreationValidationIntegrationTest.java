package com.theok.kra.app.payment;

import static com.theok.kra.shell.payment.generated.jooq.Tables.PAYMENT;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.stripe.StripeClient;
import com.stripe.exception.StripeException;
import com.stripe.model.PaymentIntent;
import com.stripe.net.RequestOptions;
import com.stripe.param.PaymentIntentCreateParams;
import com.stripe.service.PaymentIntentService;
import com.stripe.service.V1Services;
import com.theok.kra.app.testsupport.payment.PaymentWorkflowPersistenceTestSupport;
import com.theok.kra.shell.payment.workflow.operations.PaymentCreationRequiresReconciliation;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Function;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;

/** Covers commercial validation of successful Stripe intent-creation responses. */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class PaymentIntentCreationValidationIntegrationTest extends PaymentWorkflowPersistenceTestSupport {
  @Test
  void mismatchedStripeCreationResponsesRemainUncertainAndHidden() throws StripeException {
    List<Function<UUID, PaymentIntent>> responses =
        List.of(
            paymentId -> createdIntent("", paymentId, 100, "aud"),
            paymentId -> createdIntent("pi_test_" + UUID.randomUUID(), paymentId, 101, "aud"),
            paymentId -> createdIntent("pi_test_" + UUID.randomUUID(), paymentId, 100, "usd"),
            ignored ->
                createdIntent("pi_test_" + UUID.randomUUID(), UUID.randomUUID(), 100, "aud"));

    for (var response : responses) {
      var payment = registerPaymentForTest();
      var stripe = stripeCreating(response.apply(payment.paymentId()));
      assertThrows(
          PaymentCreationRequiresReconciliation.class,
          () -> workflowOperations(stripe).initialise(payment.paymentRequestId()));
      var row =
          fixture
              .jooq()
              .execute(
                  dsl ->
                      dsl.select(
                              PAYMENT.PROVIDER_PAYMENT_ID,
                              PAYMENT.INTENT_CREATION_STATE,
                              PAYMENT.RECONCILIATION_REQUIRED)
                          .from(PAYMENT)
                          .where(PAYMENT.ID.eq(payment.paymentId()))
                          .fetchSingle());
      assertNull(row.get(PAYMENT.PROVIDER_PAYMENT_ID));
      assertEquals("UNCERTAIN", row.get(PAYMENT.INTENT_CREATION_STATE));
      assertEquals(true, row.get(PAYMENT.RECONCILIATION_REQUIRED));
    }
  }

  private static StripeClient stripeCreating(PaymentIntent response) throws StripeException {
    var stripe = mock(StripeClient.class);
    var services = mock(V1Services.class);
    var intents = mock(PaymentIntentService.class);
    when(stripe.v1()).thenReturn(services);
    when(services.paymentIntents()).thenReturn(intents);
    when(intents.create(any(PaymentIntentCreateParams.class), any(RequestOptions.class)))
        .thenReturn(response);
    return stripe;
  }

  private static PaymentIntent createdIntent(
      String intentId, UUID paymentId, long amount, String currency) {
    var intent = new PaymentIntent();
    intent.setId(intentId);
    intent.setClientSecret(intentId + "_secret");
    intent.setAmount(amount);
    intent.setCurrency(currency);
    intent.setMetadata(Map.of("kra_payment_id", paymentId.toString()));
    intent.setStatus("requires_payment_method");
    return intent;
  }
}
