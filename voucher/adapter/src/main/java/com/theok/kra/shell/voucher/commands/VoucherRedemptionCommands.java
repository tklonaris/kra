package com.theok.kra.shell.voucher.commands;

import com.theok.kra.core.voucher.domain.RedemptionOutcome;
import com.theok.kra.shell.voucher.persistence.VoucherRedemptionPersister;
import java.util.UUID;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

/** Defines the redemption write unit and its Spring-managed transaction boundary. */
@Component
public class VoucherRedemptionCommands {
  private final VoucherRedemptionPersister redemptionPersister;

  public VoucherRedemptionCommands(VoucherRedemptionPersister redemptionPersister) {
    this.redemptionPersister = redemptionPersister;
  }

  @Transactional
  public RedemptionOutcome redeem(RedeemSpec command) {
    return redemptionPersister.redeemAtomically(command.requestId(), command.voucherId());
  }

  public record RedeemSpec(UUID requestId, UUID voucherId) {}
}
