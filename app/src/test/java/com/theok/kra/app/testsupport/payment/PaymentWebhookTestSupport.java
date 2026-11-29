package com.theok.kra.app.testsupport.payment;

import com.theok.kra.platform.database.json.JooqJsonSupport;
import java.nio.charset.StandardCharsets;
import java.util.HexFormat;
import java.util.UUID;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

public final class PaymentWebhookTestSupport {
  public static final String WEBHOOK_SECRET = "whsec_test_unused";

  private PaymentWebhookTestSupport() {}

  public static SignedStripeWebhook paymentIntentSucceeded(
      String stripeEventId, UUID paymentId, String intentId) {
    var body = paymentIntentBody(stripeEventId, paymentId, intentId);
    return new SignedStripeWebhook(body, signature(body));
  }

  public static String paymentIntentBody(String stripeEventId, UUID paymentId, String intentId) {
    return paymentIntentBody(stripeEventId, paymentId, intentId, 100, "aud");
  }

  public static String paymentIntentBody(
      String stripeEventId, UUID paymentId, String intentId, long amountMinor, String currency) {
    return webhookBody(
        stripeEventId,
        "payment_intent.succeeded",
        "payment_intent",
        intentId,
        paymentId,
        amountMinor,
        currency);
  }

  public static String webhookBody(
      String stripeEventId, String eventType, String objectType, String objectId, UUID paymentId) {
    return webhookBody(stripeEventId, eventType, objectType, objectId, paymentId, 100, "aud");
  }

  public static String webhookBody(
      String stripeEventId,
      String eventType,
      String objectType,
      String objectId,
      UUID paymentId,
      long amountMinor,
      String currency) {
    var mapper = JooqJsonSupport.objectMapper();
    var event =
        mapper
            .createObjectNode()
            .put("id", stripeEventId)
            .put("type", eventType)
            .put("livemode", false);
    event
        .putObject("data")
        .putObject("object")
        .put("object", objectType)
        .put("id", objectId)
        .put("amount", amountMinor)
        .put("currency", currency)
        .putObject("metadata")
        .put("kra_payment_id", paymentId.toString());
    return event.toString();
  }

  public static String signature(String body) {
    try {
      var timestamp = System.currentTimeMillis() / 1000;
      var mac = Mac.getInstance("HmacSHA256");
      mac.init(new SecretKeySpec(WEBHOOK_SECRET.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
      var hash = mac.doFinal((timestamp + "." + body).getBytes(StandardCharsets.UTF_8));
      return "t=" + timestamp + ",v1=" + HexFormat.of().formatHex(hash);
    } catch (Exception failure) {
      throw new IllegalStateException("Could not sign test webhook", failure);
    }
  }

  public record SignedStripeWebhook(String body, String signature) {}
}
