package com.theok.kra.shell.payment.persistence.request;

import static com.theok.kra.shell.payment.generated.jooq.Tables.PAYMENT_REQUEST;
import static java.util.Objects.requireNonNull;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.theok.kra.core.payment.domain.PaymentOwnerId;
import com.theok.kra.core.payment.domain.PaymentRequestStatus;
import com.theok.kra.core.payment.domain.PaymentSpec;
import com.theok.kra.core.payment.dto.PaymentRequestAcceptance;
import com.theok.kra.platform.database.TransactionalJooqExecutor;
import com.theok.kra.shell.payment.configuration.PaymentTemporalProperties;
import com.theok.kra.shell.payment.persistence.delivery.PaymentEventType;
import com.theok.kra.shell.payment.persistence.delivery.PaymentOutboxAppender;
import java.time.OffsetDateTime;
import java.util.UUID;
import org.jooq.Condition;
import org.jooq.DSLContext;
import org.jooq.Record;
import org.jooq.impl.DSL;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Component;

/** Atomically accepts one commercial request and its saga wake-up. */
@Component
@Profile("payments")
public class PaymentRequestPersister {
  private final TransactionalJooqExecutor jooq;
  private final ObjectMapper objectMapper;
  private final PaymentTemporalProperties timing;

  public PaymentRequestPersister(
      TransactionalJooqExecutor jooq, ObjectMapper objectMapper, PaymentTemporalProperties timing) {
    this.jooq = jooq;
    this.objectMapper = objectMapper;
    this.timing = timing;
  }

  public PaymentRequestAcceptance accept(
      UUID idempotencyKey, PaymentOwnerId ownerId, PaymentSpec spec) {
    return jooq.execute(
        dsl -> {
          var requestId = UUID.randomUUID();
          var acceptedAt = databaseNow(dsl);
          var checkoutDeadline = truncateToMicros(acceptedAt.plus(timing.checkoutWindow()));
          var processingDeadline = truncateToMicros(acceptedAt.plus(timing.processingWindow()));
          if (insertRequest(
              dsl,
              requestId,
              idempotencyKey,
              ownerId,
              spec,
              acceptedAt,
              checkoutDeadline,
              processingDeadline)) {
            PaymentRequestLifecycleEvents.append(
                dsl,
                requestId,
                PaymentRequestLifecycleEventType.ACCEPTED,
                PaymentRequestStatus.ACCEPTED);
            PaymentOutboxAppender.append(
                dsl, requestId, PaymentEventType.REQUEST_ACCEPTED, objectMapper);
            return acceptance(requestId, spec, checkoutDeadline);
          }
          var recorded = loadByIdempotencyKey(dsl, ownerId, idempotencyKey);
          if (recorded == null) {
            recorded = loadByPurchaseReference(dsl, ownerId, spec.purchaseReference());
          }
          if (recorded == null) {
            throw new IllegalStateException(
                "Payment request uniqueness conflict without a recorded request");
          }
          if (!matches(recorded, spec)) {
            throw new PaymentRequestPersistenceConflict();
          }
          return recorded;
        });
  }

  private boolean insertRequest(
      DSLContext dsl,
      UUID requestId,
      UUID idempotencyKey,
      PaymentOwnerId ownerId,
      PaymentSpec spec,
      OffsetDateTime acceptedAt,
      OffsetDateTime checkoutDeadline,
      OffsetDateTime processingDeadline) {
    return dsl.insertInto(PAYMENT_REQUEST)
            .set(PAYMENT_REQUEST.ID, requestId)
            .set(PAYMENT_REQUEST.OWNER_ID, ownerId.value())
            .set(PAYMENT_REQUEST.IDEMPOTENCY_KEY, idempotencyKey)
            .set(PAYMENT_REQUEST.PURCHASE_REFERENCE, spec.purchaseReference())
            .set(PAYMENT_REQUEST.AMOUNT_MINOR, spec.amountMinor())
            .set(PAYMENT_REQUEST.CURRENCY, spec.currency())
            .set(PAYMENT_REQUEST.STATUS, PaymentRequestStatus.ACCEPTED.name())
            .set(PAYMENT_REQUEST.CREATED_AT, acceptedAt)
            .set(PAYMENT_REQUEST.CHECKOUT_DEADLINE_AT, checkoutDeadline)
            .set(PAYMENT_REQUEST.PROCESSING_DEADLINE_AT, processingDeadline)
            .onConflict()
            .doNothing()
            .execute()
        == 1;
  }

  private PaymentRequestAcceptance loadByIdempotencyKey(
      DSLContext dsl, PaymentOwnerId ownerId, UUID idempotencyKey) {
    return loadAcceptance(
        dsl,
        PAYMENT_REQUEST
            .OWNER_ID
            .eq(ownerId.value())
            .and(PAYMENT_REQUEST.IDEMPOTENCY_KEY.eq(idempotencyKey)));
  }

  private PaymentRequestAcceptance loadByPurchaseReference(
      DSLContext dsl, PaymentOwnerId ownerId, UUID purchaseReference) {
    return loadAcceptance(
        dsl,
        PAYMENT_REQUEST
            .OWNER_ID
            .eq(ownerId.value())
            .and(PAYMENT_REQUEST.PURCHASE_REFERENCE.eq(purchaseReference)));
  }

  private PaymentRequestAcceptance loadAcceptance(DSLContext dsl, Condition condition) {
    var record =
        dsl.select(
                PAYMENT_REQUEST.ID,
                PAYMENT_REQUEST.PURCHASE_REFERENCE,
                PAYMENT_REQUEST.AMOUNT_MINOR,
                PAYMENT_REQUEST.CURRENCY,
                PAYMENT_REQUEST.CHECKOUT_DEADLINE_AT)
            .from(PAYMENT_REQUEST)
            .where(condition)
            .fetchOne();
    return record == null ? null : acceptance(record);
  }

  private PaymentRequestAcceptance acceptance(
      UUID id, PaymentSpec spec, OffsetDateTime checkoutDeadline) {
    return new PaymentRequestAcceptance(
        id,
        spec.purchaseReference(),
        spec.amountMinor(),
        spec.currency(),
        PaymentRequestStatus.ACCEPTED,
        checkoutDeadline.toInstant());
  }

  private PaymentRequestAcceptance acceptance(Record record) {
    return new PaymentRequestAcceptance(
        requireNonNull(record.get(PAYMENT_REQUEST.ID)),
        requireNonNull(record.get(PAYMENT_REQUEST.PURCHASE_REFERENCE)),
        requireNonNull(record.get(PAYMENT_REQUEST.AMOUNT_MINOR)),
        requireNonNull(record.get(PAYMENT_REQUEST.CURRENCY)).trim(),
        PaymentRequestStatus.ACCEPTED,
        requireNonNull(record.get(PAYMENT_REQUEST.CHECKOUT_DEADLINE_AT)).toInstant());
  }

  private boolean matches(PaymentRequestAcceptance acceptance, PaymentSpec spec) {
    return acceptance.purchaseReference().equals(spec.purchaseReference())
        && acceptance.amountMinor() == spec.amountMinor()
        && acceptance.currency().equals(spec.currency());
  }

  private OffsetDateTime databaseNow(DSLContext dsl) {
    return requireNonNull(dsl.select(DSL.currentOffsetDateTime()).fetchSingle().value1());
  }

  private OffsetDateTime truncateToMicros(OffsetDateTime value) {
    return value.withNano(value.getNano() / 1_000 * 1_000);
  }
}
