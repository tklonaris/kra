package com.theok.kra.core.voucher.domain;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.util.UUID;
import org.junit.jupiter.api.Test;

class VoucherTest {
  @Test
  void createsVoucherWithAllCapacityRemaining() {
    var voucher = Voucher.create(UUID.randomUUID(), 3);
    assertEquals(3, voucher.initialCapacity());
    assertEquals(3, voucher.remaining());
  }

  @Test
  void rejectsNonPositiveCapacity() {
    assertThrows(IllegalArgumentException.class, () -> Voucher.create(UUID.randomUUID(), 0));
    assertThrows(IllegalArgumentException.class, () -> Voucher.create(UUID.randomUUID(), -1));
  }
}
