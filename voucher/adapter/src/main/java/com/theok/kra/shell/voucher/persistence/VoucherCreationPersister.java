package com.theok.kra.shell.voucher.persistence;

import com.theok.kra.core.voucher.domain.Voucher;
import com.theok.kra.shell.voucher.persistence.entity.VoucherEntity;
import org.springframework.data.jdbc.core.JdbcAggregateTemplate;
import org.springframework.stereotype.Component;

@Component
public class VoucherCreationPersister {
  private final JdbcAggregateTemplate template;

  public VoucherCreationPersister(JdbcAggregateTemplate template) {
    this.template = template;
  }

  public void create(Voucher voucher) {
    template.insert(
        new VoucherEntity(voucher.id(), voucher.initialCapacity(), voucher.remaining()));
  }
}
