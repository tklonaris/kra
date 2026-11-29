package com.theok.kra.shell.voucher.commands;

import com.theok.kra.core.voucher.domain.Voucher;
import com.theok.kra.core.voucher.dto.VoucherDetails;
import com.theok.kra.shell.voucher.persistence.VoucherCreationPersister;
import java.util.UUID;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

@Component
public class VoucherCreationCommands {
  private final VoucherCreationPersister voucherCreationPersister;

  public VoucherCreationCommands(VoucherCreationPersister voucherCreationPersister) {
    this.voucherCreationPersister = voucherCreationPersister;
  }

  @Transactional
  public VoucherDetails create(CreateSpec command) {
    var voucher = Voucher.create(UUID.randomUUID(), command.initialCapacity());
    voucherCreationPersister.create(voucher);
    return new VoucherDetails(voucher.id(), voucher.initialCapacity(), voucher.remaining());
  }

  public record CreateSpec(int initialCapacity) {}
}
