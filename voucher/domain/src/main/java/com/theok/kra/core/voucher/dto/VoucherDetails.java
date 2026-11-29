package com.theok.kra.core.voucher.dto;

import static java.util.Objects.requireNonNull;

import java.util.UUID;

public record VoucherDetails(UUID id, int initialCapacity, int remaining) {
  public VoucherDetails {
    requireNonNull(id, "id");
  }
}
