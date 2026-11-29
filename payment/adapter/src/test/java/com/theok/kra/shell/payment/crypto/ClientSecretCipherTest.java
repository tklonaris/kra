package com.theok.kra.shell.payment.crypto;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.util.Arrays;
import org.junit.jupiter.api.Test;

class ClientSecretCipherTest {
  @Test
  void usesFreshNonceAndAuthenticatesPaymentBinding() {
    var key = new byte[32];
    for (var index = 0; index < key.length; index++) key[index] = (byte) index;
    var cipher = new ClientSecretCipher(key);
    var first = cipher.encrypt("payment-a", "pi_secret");
    var second = cipher.encrypt("payment-a", "pi_secret");
    assertFalse(Arrays.equals(first.nonce(), second.nonce()));
    assertEquals("pi_secret", cipher.decrypt("payment-a", first));
    assertThrows(IllegalStateException.class, () -> cipher.decrypt("payment-b", first));
  }
}
