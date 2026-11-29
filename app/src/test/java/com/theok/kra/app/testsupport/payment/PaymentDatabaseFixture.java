package com.theok.kra.app.testsupport.payment;

import static com.theok.kra.shell.payment.generated.jooq.Tables.PAYMENT;
import static com.theok.kra.shell.payment.generated.jooq.Tables.PAYMENT_CONSUMER_EVENT;
import static com.theok.kra.shell.payment.generated.jooq.Tables.PAYMENT_LIFECYCLE_EVENT;
import static com.theok.kra.shell.payment.generated.jooq.Tables.PAYMENT_OUTBOX;
import static com.theok.kra.shell.payment.generated.jooq.Tables.PAYMENT_PROVIDER_EVENT;
import static com.theok.kra.shell.payment.generated.jooq.Tables.PAYMENT_REQUEST;
import static com.theok.kra.shell.payment.generated.jooq.Tables.PAYMENT_REQUEST_LIFECYCLE_EVENT;

import com.theok.kra.app.testsupport.infrastructure.PostgresFixture;
import com.theok.kra.platform.database.TransactionalJooqExecutor;
import com.theok.kra.platform.database.json.JooqJsonSupport;
import com.theok.kra.shell.payment.persistence.delivery.PaymentConsumerEvent;
import com.theok.kra.shell.payment.persistence.delivery.PaymentConsumerEventStatus;
import com.theok.kra.shell.payment.persistence.delivery.PaymentEventType;
import com.theok.kra.shell.payment.persistence.lifecycle.PaymentLifecycleEventType;
import java.sql.DriverManager;
import java.time.OffsetDateTime;
import java.util.UUID;
import org.testcontainers.postgresql.PostgreSQLContainer;

/** Test-only access to persistence guarantees which have no application query contract. */
public final class PaymentDatabaseFixture {
  private final TransactionalJooqExecutor jooq;
  private final PostgreSQLContainer postgres;

  public PaymentDatabaseFixture(TransactionalJooqExecutor jooq, PostgreSQLContainer postgres) {
    this.jooq = jooq;
    this.postgres = postgres;
  }

  public void reset() throws Exception {
    try (var connection =
            DriverManager.getConnection(
                PostgresFixture.jdbcUrl(postgres),
                PostgresFixture.MIGRATOR_USER,
                PostgresFixture.MIGRATOR_PASSWORD);
        var statement = connection.createStatement()) {
      statement.executeUpdate("DELETE FROM kra.payment_consumer_event");
      statement.executeUpdate("DELETE FROM kra.payment_webhook_handoff");
      statement.executeUpdate("DELETE FROM kra.payment_outbox");
      statement.executeUpdate("DELETE FROM kra.payment_provider_event");
      statement.executeUpdate("DELETE FROM kra.payment_lifecycle_event");
      statement.executeUpdate("DELETE FROM kra.payment");
      statement.executeUpdate("DELETE FROM kra.payment_request_lifecycle_event");
      statement.executeUpdate("DELETE FROM kra.payment_request");
    }
  }

  public PaymentConsumerEventStatus consumerEventStatus(UUID eventId) {
    return jooq.execute(
        dsl -> {
          var value =
              dsl.select(PAYMENT_CONSUMER_EVENT.DELIVERY_STATUS)
                  .from(PAYMENT_CONSUMER_EVENT)
                  .where(PAYMENT_CONSUMER_EVENT.EVENT_ID.eq(eventId))
                  .fetchOne(PAYMENT_CONSUMER_EVENT.DELIVERY_STATUS);
          return value == null ? null : PaymentConsumerEventStatus.valueOf(value);
        });
  }

  public int outboxCount(UUID paymentId, String eventType) {
    return jooq.execute(
        dsl ->
            dsl.fetchCount(
                PAYMENT_OUTBOX,
                PAYMENT_OUTBOX
                    .PAYMENT_ID
                    .eq(paymentId)
                    .and(PAYMENT_OUTBOX.EVENT_TYPE.eq(eventType))));
  }

  public int lifecycleEventCount(UUID paymentId, PaymentLifecycleEventType eventType) {
    return jooq.execute(
        dsl ->
            dsl.fetchCount(
                PAYMENT_LIFECYCLE_EVENT,
                PAYMENT_LIFECYCLE_EVENT
                    .PAYMENT_ID
                    .eq(paymentId)
                    .and(PAYMENT_LIFECYCLE_EVENT.EVENT_TYPE.eq(eventType.name()))));
  }

  public OffsetDateTime lifecycleEventCreatedAt(
      UUID paymentId, PaymentLifecycleEventType eventType) {
    return jooq.execute(
        dsl ->
            dsl.select(PAYMENT_LIFECYCLE_EVENT.CREATED_AT)
                .from(PAYMENT_LIFECYCLE_EVENT)
                .where(PAYMENT_LIFECYCLE_EVENT.PAYMENT_ID.eq(paymentId))
                .and(PAYMENT_LIFECYCLE_EVENT.EVENT_TYPE.eq(eventType.name()))
                .fetchOne(PAYMENT_LIFECYCLE_EVENT.CREATED_AT));
  }

  public int providerEventCount(String stripeEventId) {
    return jooq.execute(
        dsl ->
            dsl.fetchCount(
                PAYMENT_PROVIDER_EVENT,
                PAYMENT_PROVIDER_EVENT.PROVIDER_EVENT_ID.eq(stripeEventId)));
  }

  public PaymentConsumerEvent webhookConsumerEvent(UUID paymentId) {
    return jooq.execute(
        dsl -> {
          var row =
              dsl.select(
                      PAYMENT_OUTBOX.EVENT_ID,
                      PAYMENT_OUTBOX.PAYLOAD,
                      PAYMENT_OUTBOX.PAYMENT_REQUEST_ID,
                      PAYMENT_OUTBOX.PAYMENT_ID)
                  .from(PAYMENT_OUTBOX)
                  .where(PAYMENT_OUTBOX.PAYMENT_ID.eq(paymentId))
                  .and(PAYMENT_OUTBOX.EVENT_TYPE.eq("PaymentWebhookReceived"))
                  .fetchSingle();
          return new PaymentConsumerEvent(
              row.get(PAYMENT_OUTBOX.EVENT_ID),
              row.get(PAYMENT_OUTBOX.PAYMENT_REQUEST_ID),
              row.get(PAYMENT_OUTBOX.PAYMENT_ID),
              PaymentEventType.WEBHOOK_RECEIVED,
              row.get(PAYMENT_OUTBOX.PAYLOAD).required("stripeEventId").asText());
        });
  }

  public int terminalOutboxCount(UUID paymentId) {
    return jooq.execute(
        dsl ->
            dsl.fetchCount(
                PAYMENT_OUTBOX,
                PAYMENT_OUTBOX
                    .PAYMENT_ID
                    .eq(paymentId)
                    .and(PAYMENT_OUTBOX.EVENT_TYPE.in("PaymentSucceeded", "PaymentCancelled"))));
  }

  public void insertTerminalOutbox(UUID requestId, UUID paymentId, String eventType) {
    jooq.execute(
        dsl ->
            dsl.insertInto(PAYMENT_OUTBOX)
                .set(PAYMENT_OUTBOX.EVENT_ID, UUID.randomUUID())
                .set(PAYMENT_OUTBOX.AGGREGATE_ID, requestId)
                .set(PAYMENT_OUTBOX.AGGREGATE_TYPE, "payment")
                .set(PAYMENT_OUTBOX.PAYMENT_REQUEST_ID, requestId)
                .set(PAYMENT_OUTBOX.PAYMENT_ID, paymentId)
                .set(PAYMENT_OUTBOX.EVENT_TYPE, eventType)
                .set(PAYMENT_OUTBOX.PAYLOAD, JooqJsonSupport.objectMapper().createObjectNode())
                .execute());
  }

  public boolean stripeEventApplied(String stripeEventId, String stripeStatus) {
    return jooq.execute(
        dsl -> {
          var row =
              dsl.select(PAYMENT_PROVIDER_EVENT.APPLIED_AT, PAYMENT_PROVIDER_EVENT.PROVIDER_STATUS)
                  .from(PAYMENT_PROVIDER_EVENT)
                  .where(PAYMENT_PROVIDER_EVENT.PROVIDER_EVENT_ID.eq(stripeEventId))
                  .fetchOne();
          return row != null
              && row.get(PAYMENT_PROVIDER_EVENT.APPLIED_AT) != null
              && stripeStatus.equals(row.get(PAYMENT_PROVIDER_EVENT.PROVIDER_STATUS));
        });
  }

  public int paymentRequestOutboxCount(UUID requestId, String eventType) {
    return jooq.execute(
        dsl ->
            dsl.fetchCount(
                PAYMENT_OUTBOX,
                PAYMENT_OUTBOX
                    .PAYMENT_REQUEST_ID
                    .eq(requestId)
                    .and(PAYMENT_OUTBOX.EVENT_TYPE.eq(eventType))));
  }

  public int paymentRequestLifecycleEventCount(UUID requestId, String eventType) {
    return jooq.execute(
        dsl ->
            dsl.fetchCount(
                PAYMENT_REQUEST_LIFECYCLE_EVENT,
                PAYMENT_REQUEST_LIFECYCLE_EVENT
                    .PAYMENT_REQUEST_ID
                    .eq(requestId)
                    .and(PAYMENT_REQUEST_LIFECYCLE_EVENT.EVENT_TYPE.eq(eventType))));
  }

  public String paymentRequestStatus(UUID requestId) {
    return jooq.execute(
        dsl ->
            dsl.select(PAYMENT_REQUEST.STATUS)
                .from(PAYMENT_REQUEST)
                .where(PAYMENT_REQUEST.ID.eq(requestId))
                .fetchOne(PAYMENT_REQUEST.STATUS));
  }

  public int paymentCount(UUID requestId) {
    return jooq.execute(dsl -> dsl.fetchCount(PAYMENT, PAYMENT.PAYMENT_REQUEST_ID.eq(requestId)));
  }

  public void elapseCheckoutDeadline(UUID requestId) {
    jooq.execute(
        dsl ->
            dsl.update(PAYMENT_REQUEST)
                .set(PAYMENT_REQUEST.CHECKOUT_DEADLINE_AT, OffsetDateTime.now().minusMinutes(1))
                .where(PAYMENT_REQUEST.ID.eq(requestId))
                .execute());
  }

  public void elapseProcessingDeadline(UUID requestId) {
    jooq.execute(
        dsl ->
            dsl.update(PAYMENT_REQUEST)
                .set(PAYMENT_REQUEST.PROCESSING_DEADLINE_AT, OffsetDateTime.now().minusMinutes(1))
                .where(PAYMENT_REQUEST.ID.eq(requestId))
                .execute());
  }

  public void claimProviderIntentCreation(UUID paymentId) {
    jooq.execute(
        dsl ->
            dsl.update(PAYMENT)
                .set(PAYMENT.INTENT_CREATION_STATE, "ATTEMPTING")
                .set(PAYMENT.CREATION_OPERATION_ID, UUID.randomUUID())
                .set(PAYMENT.PROVIDER_IDEMPOTENCY_KEY, "claimed-intent-key")
                .set(PAYMENT.CREATION_REQUEST_FINGERPRINT, "100:AUD:automatic-card")
                .set(PAYMENT.CREATION_ATTEMPTED_AT, OffsetDateTime.now())
                .where(PAYMENT.ID.eq(paymentId))
                .execute());
  }

  public PaymentRequestLifecycleTransition paymentRequestLifecycleTransition(
      UUID requestId, String eventType) {
    return jooq.execute(
        dsl -> {
          var row =
              dsl.select(
                      PAYMENT_REQUEST_LIFECYCLE_EVENT.FROM_STATUS,
                      PAYMENT_REQUEST_LIFECYCLE_EVENT.TO_STATUS,
                      PAYMENT_REQUEST_LIFECYCLE_EVENT.REASON)
                  .from(PAYMENT_REQUEST_LIFECYCLE_EVENT)
                  .where(PAYMENT_REQUEST_LIFECYCLE_EVENT.PAYMENT_REQUEST_ID.eq(requestId))
                  .and(PAYMENT_REQUEST_LIFECYCLE_EVENT.EVENT_TYPE.eq(eventType))
                  .fetchOne();
          return row == null
              ? null
              : new PaymentRequestLifecycleTransition(
                  row.get(PAYMENT_REQUEST_LIFECYCLE_EVENT.FROM_STATUS),
                  row.get(PAYMENT_REQUEST_LIFECYCLE_EVENT.TO_STATUS),
                  row.get(PAYMENT_REQUEST_LIFECYCLE_EVENT.REASON));
        });
  }

  public record PaymentRequestLifecycleTransition(
      String fromStatus, String toStatus, String reason) {}
}
