package com.theok.kra.shell.payment.configuration.stripe;

import java.util.Base64;
import org.springframework.boot.context.properties.ConfigurationProperties;

@ConfigurationProperties("payments.stripe")
public record PaymentStripeProperties(
    String secretKey, String webhookSecret, String clientSecretEncryptionKey) {
  public PaymentStripeProperties {
    if (secretKey == null || !secretKey.startsWith("sk_test_")) {
      throw new IllegalArgumentException("Only Stripe test-mode secret keys are supported");
    }
    if (webhookSecret == null
        || !webhookSecret.startsWith("whsec_")
        || webhookSecret.length() == 6) {
      throw new IllegalArgumentException("Stripe webhook secret must be a nonblank whsec_ value");
    }
  }

  public byte[] decodedEncryptionKey() {
    if (clientSecretEncryptionKey == null) {
      throw new IllegalArgumentException(
          "PAYMENTS_CLIENT_SECRET_ENCRYPTION_KEY must encode exactly 32 bytes");
    }
    try {
      var decoded = Base64.getDecoder().decode(clientSecretEncryptionKey);
      if (decoded.length == 32) return decoded;
    } catch (IllegalArgumentException invalid) {
      // Report invalid configuration consistently below.
    }
    throw new IllegalArgumentException(
        "PAYMENTS_CLIENT_SECRET_ENCRYPTION_KEY must encode exactly 32 bytes");
  }

  @Override
  public String toString() {
    return "PaymentStripeProperties[secretKey=<redacted>, webhookSecret=<redacted>, clientSecretEncryptionKey=<redacted>]";
  }
}
