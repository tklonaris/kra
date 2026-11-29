package com.theok.kra.shell.payment.persistence.coordination;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.theok.kra.platform.database.TransactionalJooqExecutor;
import java.util.function.Function;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

/** Opens short, transaction-bound workflow persistence sessions. */
@Component
@Profile("payments")
public class PaymentWorkflowPersister {
  private final TransactionalJooqExecutor jooq;
  private final ObjectMapper objectMapper;

  public PaymentWorkflowPersister(TransactionalJooqExecutor jooq, ObjectMapper objectMapper) {
    this.jooq = jooq;
    this.objectMapper = objectMapper;
  }

  @Transactional
  public <T> T transaction(Function<PaymentWorkflowPersistence, T> work) {
    return jooq.execute(dsl -> work.apply(new PaymentWorkflowPersistence(dsl, objectMapper)));
  }
}
