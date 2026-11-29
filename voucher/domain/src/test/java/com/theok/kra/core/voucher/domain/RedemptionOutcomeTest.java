package com.theok.kra.core.voucher.domain;

import static org.junit.jupiter.api.Assertions.assertThrows;

import java.util.UUID;
import org.junit.jupiter.api.Test;

class RedemptionOutcomeTest {
  private final UUID requestId = UUID.randomUUID();
  private final UUID voucherId = UUID.randomUUID();

  @Test
  void succeededOutcomeCannotCarryRejectionReason() {
    assertThrows(
        IllegalArgumentException.class,
        () ->
            new RedemptionOutcome(
                requestId,
                voucherId,
                RedemptionStatus.SUCCEEDED,
                RejectionReason.CAPACITY_EXHAUSTED));
  }

  @Test
  void rejectedOutcomeRequiresRejectionReason() {
    assertThrows(
        IllegalArgumentException.class,
        () -> new RedemptionOutcome(requestId, voucherId, RedemptionStatus.REJECTED));
  }
}
