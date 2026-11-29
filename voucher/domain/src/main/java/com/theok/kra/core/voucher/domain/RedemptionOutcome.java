package com.theok.kra.core.voucher.domain;

import static java.util.Objects.requireNonNull;

import java.util.UUID;

public record RedemptionOutcome(
    UUID requestId, UUID voucherId, RedemptionStatus status, RejectionReason rejectionReason) {
  public RedemptionOutcome {
    requireNonNull(requestId, "requestId");
    requireNonNull(voucherId, "voucherId");
    requireNonNull(status, "status");
    if ((status == RedemptionStatus.SUCCEEDED) != (rejectionReason == null)) {
      throw new IllegalArgumentException(
          "A succeeded redemption has no rejection reason; a rejected redemption has one");
    }
  }

  public RedemptionOutcome(UUID requestId, UUID voucherId, RedemptionStatus status) {
    this(requestId, voucherId, status, null);
  }
}
