package com.theok.kra.shell.payment.workflow.stripe;

import com.stripe.StripeClient;
import com.stripe.exception.StripeException;
import com.stripe.model.PaymentIntent;
import com.stripe.net.RequestOptions;
import com.stripe.param.PaymentIntentCancelParams;
import com.stripe.param.PaymentIntentCreateParams;

/** Isolates Stripe's synchronous Java client from workflow orchestration. */
public final class StripePaymentGateway {
  private final StripeClient client;

  public StripePaymentGateway(StripeClient client) {
    this.client = client;
  }

  public PaymentIntent create(PaymentIntentCreateParams params, RequestOptions options)
      throws StripeException {
    return client.v1().paymentIntents().create(params, options);
  }

  public PaymentIntent retrieve(String intentId) throws StripeException {
    return client.v1().paymentIntents().retrieve(intentId);
  }

  public PaymentIntent cancel(
      String intentId, PaymentIntentCancelParams params, RequestOptions options)
      throws StripeException {
    return client.v1().paymentIntents().cancel(intentId, params, options);
  }
}
