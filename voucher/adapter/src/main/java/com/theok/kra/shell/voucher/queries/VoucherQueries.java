package com.theok.kra.shell.voucher.queries;

import static com.theok.kra.shell.voucher.generated.jooq.Tables.VOUCHER;

import com.theok.kra.core.voucher.dto.VoucherDetails;
import com.theok.kra.platform.database.TransactionalJooqExecutor;
import java.util.UUID;
import org.springframework.stereotype.Component;

@Component
public class VoucherQueries {
  private final TransactionalJooqExecutor jooq;

  public VoucherQueries(TransactionalJooqExecutor jooq) {
    this.jooq = jooq;
  }

  public VoucherDetails details(UUID id) {
    return jooq.execute(
        dsl ->
            dsl.select(VOUCHER.ID, VOUCHER.INITIAL_CAPACITY, VOUCHER.REMAINING)
                .from(VOUCHER)
                .where(VOUCHER.ID.eq(id))
                .fetchOneInto(VoucherDetails.class));
  }
}
