package com.theok.kra.app.testsupport.payment;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import com.stripe.exception.StripeException;
import com.stripe.net.RequestOptions;
import com.stripe.param.PaymentIntentCreateParams;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class PaymentWorkflowStripeFakeTest {
  @Test
  void preservesCreateIdempotencyAndRejectsConflictingParameters() throws StripeException {
    var stripe = new PaymentWorkflowStripeFake();
    var key = "test-key-" + UUID.randomUUID();
    var matching = paymentIntentParams(100);
    var options = RequestOptions.builder().setIdempotencyKey(key).build();

    var first = stripe.client().v1().paymentIntents().create(matching, options);
    var second = stripe.client().v1().paymentIntents().create(matching, options);

    assertEquals(first.getId(), second.getId());
    assertEquals(1, stripe.createCount());
    assertThrows(
        IllegalStateException.class,
        () -> stripe.client().v1().paymentIntents().create(paymentIntentParams(200), options));
  }

  private static PaymentIntentCreateParams paymentIntentParams(long amount) {
    return PaymentIntentCreateParams.builder()
        .setAmount(amount)
        .setCurrency("aud")
        .putMetadata("kra_payment_id", UUID.randomUUID().toString())
        .build();
  }
}
