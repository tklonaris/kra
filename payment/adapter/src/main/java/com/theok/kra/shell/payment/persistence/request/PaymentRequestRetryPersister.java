package com.theok.kra.shell.payment.persistence.request;

import static com.theok.kra.shell.payment.generated.jooq.Tables.PAYMENT_REQUEST;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.theok.kra.core.payment.domain.PaymentRequestRetryResult;
import com.theok.kra.core.payment.domain.PaymentRequestStatus;
import com.theok.kra.platform.database.TransactionalJooqExecutor;
import com.theok.kra.shell.payment.persistence.delivery.PaymentEventType;
import com.theok.kra.shell.payment.persistence.delivery.PaymentOutboxAppender;
import java.util.UUID;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Component;

/** Durable, operator-authorised recovery request. The saga still owns all business work. */
@Component
@Profile("payments")
public class PaymentRequestRetryPersister {
  private final TransactionalJooqExecutor jooq;
  private final ObjectMapper objectMapper;

  public PaymentRequestRetryPersister(TransactionalJooqExecutor jooq, ObjectMapper objectMapper) {
    this.jooq = jooq;
    this.objectMapper = objectMapper;
  }

  public PaymentRequestRetryResult requestRetry(UUID requestId, String subject, String reason) {
    return jooq.execute(
        dsl -> {
          var status =
              dsl.select(PAYMENT_REQUEST.STATUS)
                  .from(PAYMENT_REQUEST)
                  .where(PAYMENT_REQUEST.ID.eq(requestId))
                  .forUpdate()
                  .fetchOne(PAYMENT_REQUEST.STATUS);
          if (status == null) {
            return PaymentRequestRetryResult.NOT_FOUND;
          }
          if (!PaymentRequestStatus.valueOf(status).allowsOperationalRetry()) {
            return PaymentRequestRetryResult.NOT_ELIGIBLE;
          }
          PaymentRequestLifecycleEvents.appendOperatorRetry(dsl, requestId, reason, subject);
          PaymentOutboxAppender.append(
              dsl, requestId, PaymentEventType.RETRY_REQUESTED, objectMapper);
          return PaymentRequestRetryResult.ACCEPTED;
        });
  }
}
