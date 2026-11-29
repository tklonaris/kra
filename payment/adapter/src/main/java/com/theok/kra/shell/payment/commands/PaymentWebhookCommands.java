package com.theok.kra.shell.payment.commands;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.stripe.exception.SignatureVerificationException;
import com.stripe.net.Webhook;
import com.theok.kra.shell.payment.configuration.stripe.PaymentStripeProperties;
import com.theok.kra.shell.payment.persistence.delivery.PaymentStripeEvent;
import com.theok.kra.shell.payment.persistence.delivery.PaymentStripeEventPersister;
import com.theok.kra.shell.payment.persistence.delivery.WebhookAcceptance;
import java.io.IOException;
import java.util.UUID;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

/** HTTP ingress persists a verified Stripe delivery and its worker hand-off atomically. */
@Component
@Profile("payments")
public class PaymentWebhookCommands {
  private final PaymentStripeEventPersister stripeEventPersister;
  private final PaymentStripeProperties stripe;
  private final ObjectMapper objectMapper;

  public PaymentWebhookCommands(
      PaymentStripeEventPersister stripeEventPersister,
      PaymentStripeProperties stripe,
      ObjectMapper objectMapper) {
    this.stripeEventPersister = stripeEventPersister;
    this.stripe = stripe;
    this.objectMapper = objectMapper;
  }

  @Transactional
  public WebhookAcceptance accept(String rawBody, String signature) {
    var event = verifiedPaymentIntentEvent(rawBody, signature);
    return event == null ? WebhookAcceptance.IGNORED : stripeEventPersister.record(event);
  }

  private PaymentStripeEvent verifiedPaymentIntentEvent(String rawBody, String signature) {
    try {
      Webhook.constructEvent(rawBody, signature, stripe.webhookSecret());
      var json = objectMapper.readTree(rawBody);
      var liveMode = json.required("livemode");
      if (!liveMode.isBoolean() || liveMode.booleanValue()) throw new InvalidStripeWebhook();
      var eventType = requiredText(json, "type");
      var intent = json.required("data").required("object");
      if (!eventType.startsWith("payment_intent.")
          || !"payment_intent".equals(requiredText(intent, "object"))) {
        return null;
      }
      var candidate = intent.path("metadata").path("kra_payment_id").asText(null);
      UUID candidatePaymentId = null;
      if (candidate != null) {
        try {
          candidatePaymentId = UUID.fromString(candidate);
        } catch (IllegalArgumentException ignored) {
          /* audit only if metadata is invalid */
        }
      }
      var amount = intent.required("amount");
      if (!amount.isIntegralNumber()) throw new InvalidStripeWebhook();
      return new PaymentStripeEvent(
          requiredText(json, "id"),
          requiredText(intent, "id"),
          eventType,
          amount.longValue(),
          requiredText(intent, "currency"),
          candidatePaymentId);
    } catch (SignatureVerificationException | RuntimeException | IOException invalid) {
      throw new InvalidStripeWebhook();
    }
  }

  private String requiredText(JsonNode node, String field) {
    var value = node.required(field).textValue();
    if (value == null || value.isBlank()) throw new InvalidStripeWebhook();
    return value;
  }
}
