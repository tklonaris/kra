package com.theok.kra.shell.payment.crypto;

import static java.util.Objects.requireNonNull;

import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.SecureRandom;
import java.util.Arrays;
import javax.crypto.Cipher;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;

/** AES-256-GCM envelope. The payment ID makes ciphertext non-transferable between rows. */
public final class ClientSecretCipher {
  private static final int NONCE_BYTES = 12;
  private static final int TAG_BYTES = 16;
  private static final int TAG_BITS = 128;

  private final byte[] key;
  private final SecureRandom random = new SecureRandom();

  public ClientSecretCipher(byte[] key) {
    requireNonNull(key, "Encryption key is required");
    if (key.length != 32) {
      throw new IllegalArgumentException("AES-256 requires a 32-byte key");
    }
    this.key = key.clone();
  }

  public EncryptedClientSecret encrypt(String paymentId, String plainText) {
    try {
      var nonce = new byte[NONCE_BYTES];
      random.nextBytes(nonce);
      var cipher = cipher(Cipher.ENCRYPT_MODE, paymentId, nonce);
      var combined = cipher.doFinal(plainText.getBytes(StandardCharsets.UTF_8));
      return new EncryptedClientSecret(
          nonce,
          Arrays.copyOfRange(combined, 0, combined.length - TAG_BYTES),
          Arrays.copyOfRange(combined, combined.length - TAG_BYTES, combined.length));
    } catch (GeneralSecurityException exception) {
      throw new IllegalStateException("Cannot encrypt payment client secret", exception);
    }
  }

  public String decrypt(String paymentId, EncryptedClientSecret encrypted) {
    try {
      var cipher = cipher(Cipher.DECRYPT_MODE, paymentId, encrypted.nonce());
      var ciphertext = encrypted.ciphertext();
      var tag = encrypted.tag();
      var combined = Arrays.copyOf(ciphertext, ciphertext.length + tag.length);
      System.arraycopy(tag, 0, combined, ciphertext.length, tag.length);
      return new String(cipher.doFinal(combined), StandardCharsets.UTF_8);
    } catch (GeneralSecurityException exception) {
      throw new IllegalStateException("Cannot decrypt payment client secret", exception);
    }
  }

  private Cipher cipher(int mode, String paymentId, byte[] nonce) {
    try {
      var cipher = Cipher.getInstance("AES/GCM/NoPadding");
      cipher.init(mode, new SecretKeySpec(key, "AES"), new GCMParameterSpec(TAG_BITS, nonce));
      cipher.updateAAD(paymentId.getBytes(StandardCharsets.UTF_8));
      return cipher;
    } catch (GeneralSecurityException exception) {
      throw new IllegalStateException("Cannot initialize payment client-secret cipher", exception);
    }
  }
}
