package com.theok.kra.shell.payment.configuration.stripe;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.util.Base64;
import org.junit.jupiter.api.Test;

class PaymentStripePropertiesTest {
  @Test
  void rejectsMissingOrMalformedWebhookSecrets() {
    for (var secret : new String[] {"", "webhook-secret", "whsec_"}) {
      assertThrows(IllegalArgumentException.class, () -> properties(secret));
    }
  }

  @Test
  void rejectsInvalidEncryptionKeys() {
    assertThrows(
        IllegalArgumentException.class,
        () -> properties("whsec_example", "invalid").decodedEncryptionKey());
    assertThrows(
        IllegalArgumentException.class,
        () ->
            properties("whsec_example", Base64.getEncoder().encodeToString(new byte[16]))
                .decodedEncryptionKey());
  }

  @Test
  void doesNotExposeSecretsInRecordString() {
    var properties = properties("whsec_example");
    assertFalse(properties.toString().contains("sk_test_example"));
    assertFalse(properties.toString().contains("whsec_example"));
    assertFalse(properties.toString().contains(properties.clientSecretEncryptionKey()));
  }

  private PaymentStripeProperties properties(String webhookSecret) {
    return properties(webhookSecret, Base64.getEncoder().encodeToString(new byte[32]));
  }

  private PaymentStripeProperties properties(String webhookSecret, String key) {
    return new PaymentStripeProperties("sk_test_example", webhookSecret, key);
  }
}
