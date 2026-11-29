package com.theok.kra.core.voucher.domain;

import static java.util.Objects.requireNonNull;

import java.util.UUID;

public record Voucher(UUID id, int initialCapacity, int remaining) {
  public Voucher {
    requireNonNull(id, "id");
    if (initialCapacity <= 0) {
      throw new IllegalArgumentException("Voucher capacity must be positive");
    }
    if (remaining < 0 || remaining > initialCapacity) {
      throw new IllegalArgumentException("Voucher remaining capacity is invalid");
    }
  }

  public static Voucher create(UUID id, int initialCapacity) {
    return new Voucher(id, initialCapacity, initialCapacity);
  }
}
