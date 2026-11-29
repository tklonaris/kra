package com.theok.kra.shell.payment.crypto;

public record EncryptedClientSecret(byte[] nonce, byte[] ciphertext, byte[] tag) {
  public EncryptedClientSecret {
    nonce = nonce.clone();
    ciphertext = ciphertext.clone();
    tag = tag.clone();
  }

  @Override
  public byte[] nonce() {
    return nonce.clone();
  }

  @Override
  public byte[] ciphertext() {
    return ciphertext.clone();
  }

  @Override
  public byte[] tag() {
    return tag.clone();
  }

  @Override
  public String toString() {
    return "EncryptedClientSecret[nonce=<redacted>, ciphertext=<redacted>, tag=<redacted>]";
  }
}
