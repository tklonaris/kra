package com.theok.kra.shell.payment.configuration.stripe

import com.theok.kra.shell.payment.controller.PaymentRequestSetupResponse
import com.theok.kra.shell.payment.crypto.EncryptedClientSecret
import java.util.Base64
import kotlin.test.Test
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse

class PaymentStripePropertiesTest {
  @Test
  fun `record strings redact payment secrets`() {
    val properties = properties("whsec_example")
    assertFalse(properties.toString().contains("sk_test_example"))
    assertFalse(properties.toString().contains("whsec_example"))
    assertFalse(properties.toString().contains(properties.clientSecretEncryptionKey))
    assertFalse(
        PaymentRequestSetupResponse("client-secret-value")
            .toString()
            .contains("client-secret-value"),
    )
    assertFalse(
        EncryptedClientSecret(ByteArray(1), ByteArray(1), ByteArray(1)).toString().contains("[B@"),
    )
  }

  @Test
  fun `rejects missing or malformed webhook secrets`() {
    assertFailsWith<IllegalArgumentException> { properties("") }
    assertFailsWith<IllegalArgumentException> { properties("webhook-secret") }
    assertFailsWith<IllegalArgumentException> { properties("whsec_") }
  }

  @Test
  fun `rejects a nonpositive Stripe blocking I O concurrency`() {
    assertFailsWith<IllegalArgumentException> {
      PaymentStripeProperties(
          secretKey = "sk_test_example",
          webhookSecret = "whsec_example",
          clientSecretEncryptionKey = Base64.getEncoder().encodeToString(ByteArray(32)),
          blockingIoConcurrency = 0,
      )
    }
  }

  private fun properties(webhookSecret: String) =
      PaymentStripeProperties(
          secretKey = "sk_test_example",
          webhookSecret = webhookSecret,
          clientSecretEncryptionKey = Base64.getEncoder().encodeToString(ByteArray(32)),
      )
}
