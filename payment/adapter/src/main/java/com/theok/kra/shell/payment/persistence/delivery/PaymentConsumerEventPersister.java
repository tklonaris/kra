package com.theok.kra.shell.payment.persistence.delivery;

import static com.theok.kra.shell.payment.generated.jooq.Tables.PAYMENT_CONSUMER_EVENT;
import static java.util.Objects.requireNonNull;

import com.theok.kra.platform.database.TransactionalJooqExecutor;
import java.util.Objects;
import java.util.UUID;
import org.jooq.DSLContext;
import org.jooq.impl.DSL;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

/** Persists delivery state for the feature-owned RabbitMQ consumer. */
@Component
@Profile("payments")
public class PaymentConsumerEventPersister {
  private final TransactionalJooqExecutor jooq;

  public PaymentConsumerEventPersister(TransactionalJooqExecutor jooq) {
    this.jooq = jooq;
  }

  @Transactional
  public PaymentConsumerEventStatus receive(PaymentConsumerEvent event) {
    return jooq.execute(
        dsl -> {
          var inserted =
              dsl.insertInto(PAYMENT_CONSUMER_EVENT)
                      .set(PAYMENT_CONSUMER_EVENT.EVENT_ID, event.consumerEventId())
                      .set(PAYMENT_CONSUMER_EVENT.PAYMENT_REQUEST_ID, event.paymentRequestId())
                      .set(PAYMENT_CONSUMER_EVENT.PAYMENT_ID, event.paymentId())
                      .set(PAYMENT_CONSUMER_EVENT.EVENT_TYPE, event.eventType().eventName())
                      .set(PAYMENT_CONSUMER_EVENT.PROVIDER_EVENT_ID, event.stripeEventId())
                      .set(
                          PAYMENT_CONSUMER_EVENT.DELIVERY_STATUS,
                          PaymentConsumerEventStatus.PENDING.name())
                      .set(PAYMENT_CONSUMER_EVENT.ATTEMPTS, 1)
                      .onConflict(PAYMENT_CONSUMER_EVENT.EVENT_ID)
                      .doNothing()
                      .execute()
                  == 1;
          var recorded =
              requireNonNull(
                  loadRecorded(dsl, event.consumerEventId()),
                  "Payment consumer event was not recorded");
          if (!inserted && !recorded.matches(event)) {
            throw new IllegalStateException("Consumer event ID was reused for different input");
          }
          if (!inserted && recorded.status() == PaymentConsumerEventStatus.PENDING) {
            dsl.update(PAYMENT_CONSUMER_EVENT)
                .set(PAYMENT_CONSUMER_EVENT.ATTEMPTS, PAYMENT_CONSUMER_EVENT.ATTEMPTS.plus(1))
                .set(PAYMENT_CONSUMER_EVENT.UPDATED_AT, DSL.currentOffsetDateTime())
                .where(PAYMENT_CONSUMER_EVENT.EVENT_ID.eq(event.consumerEventId()))
                .execute();
          }
          return recorded.status();
        });
  }

  @Transactional
  public int accepted(UUID eventId) {
    return updateStatus(eventId, PaymentConsumerEventStatus.ACCEPTED);
  }

  @Transactional
  public int skipped(UUID eventId) {
    return updateStatus(eventId, PaymentConsumerEventStatus.SKIPPED);
  }

  public PaymentConsumerEvent load(UUID eventId) {
    return jooq.execute(
        dsl -> {
          var recorded = loadRecorded(dsl, eventId);
          return recorded == null ? null : recorded.toEvent(eventId);
        });
  }

  @Transactional
  public int requestDlq(UUID eventId, String failure) {
    return jooq.execute(
        dsl ->
            dsl.update(PAYMENT_CONSUMER_EVENT)
                .set(
                    PAYMENT_CONSUMER_EVENT.DELIVERY_STATUS,
                    PaymentConsumerEventStatus.DLQ_REQUESTED.name())
                .set(
                    PAYMENT_CONSUMER_EVENT.LAST_FAILURE,
                    failure == null ? null : failure.substring(0, Math.min(1000, failure.length())))
                .set(PAYMENT_CONSUMER_EVENT.UPDATED_AT, DSL.currentOffsetDateTime())
                .where(PAYMENT_CONSUMER_EVENT.EVENT_ID.eq(eventId))
                .and(
                    PAYMENT_CONSUMER_EVENT.DELIVERY_STATUS.eq(
                        PaymentConsumerEventStatus.PENDING.name()))
                .execute());
  }

  private int updateStatus(UUID eventId, PaymentConsumerEventStatus status) {
    return jooq.execute(
        dsl ->
            dsl.update(PAYMENT_CONSUMER_EVENT)
                .set(PAYMENT_CONSUMER_EVENT.DELIVERY_STATUS, status.name())
                .set(PAYMENT_CONSUMER_EVENT.UPDATED_AT, DSL.currentOffsetDateTime())
                .where(PAYMENT_CONSUMER_EVENT.EVENT_ID.eq(eventId))
                .and(
                    PAYMENT_CONSUMER_EVENT.DELIVERY_STATUS.eq(
                        PaymentConsumerEventStatus.PENDING.name()))
                .execute());
  }

  private RecordedEvent loadRecorded(DSLContext dsl, UUID eventId) {
    var row =
        dsl.select(
                PAYMENT_CONSUMER_EVENT.PAYMENT_REQUEST_ID,
                PAYMENT_CONSUMER_EVENT.PAYMENT_ID,
                PAYMENT_CONSUMER_EVENT.EVENT_TYPE,
                PAYMENT_CONSUMER_EVENT.PROVIDER_EVENT_ID,
                PAYMENT_CONSUMER_EVENT.DELIVERY_STATUS)
            .from(PAYMENT_CONSUMER_EVENT)
            .where(PAYMENT_CONSUMER_EVENT.EVENT_ID.eq(eventId))
            .fetchOne();
    return row == null
        ? null
        : new RecordedEvent(
            requireNonNull(row.get(PAYMENT_CONSUMER_EVENT.PAYMENT_REQUEST_ID)),
            row.get(PAYMENT_CONSUMER_EVENT.PAYMENT_ID),
            PaymentEventType.fromEventName(
                requireNonNull(row.get(PAYMENT_CONSUMER_EVENT.EVENT_TYPE))),
            row.get(PAYMENT_CONSUMER_EVENT.PROVIDER_EVENT_ID),
            PaymentConsumerEventStatus.valueOf(
                requireNonNull(row.get(PAYMENT_CONSUMER_EVENT.DELIVERY_STATUS))));
  }

  private record RecordedEvent(
      UUID requestId,
      UUID paymentId,
      PaymentEventType type,
      String stripeEventId,
      PaymentConsumerEventStatus status) {
    PaymentConsumerEvent toEvent(UUID id) {
      return new PaymentConsumerEvent(id, requestId, paymentId, type, stripeEventId);
    }

    boolean matches(PaymentConsumerEvent event) {
      return requestId.equals(event.paymentRequestId())
          && Objects.equals(paymentId, event.paymentId())
          && type == event.eventType()
          && Objects.equals(stripeEventId, event.stripeEventId());
    }
  }
}
