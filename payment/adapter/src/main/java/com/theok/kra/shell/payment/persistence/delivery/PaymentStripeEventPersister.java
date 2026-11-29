package com.theok.kra.shell.payment.persistence.delivery;

import static com.theok.kra.shell.payment.generated.jooq.Tables.PAYMENT;
import static com.theok.kra.shell.payment.generated.jooq.Tables.PAYMENT_PROVIDER_EVENT;
import static com.theok.kra.shell.payment.generated.jooq.Tables.PAYMENT_REQUEST;
import static java.util.Objects.requireNonNull;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.theok.kra.core.payment.domain.IntentCreationState;
import com.theok.kra.platform.database.TransactionalJooqExecutor;
import java.time.OffsetDateTime;
import java.util.Locale;
import java.util.Objects;
import java.util.UUID;
import org.jooq.DSLContext;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Component;

/** PostgreSQL-backed Stripe event, payment matching, and transactional worker hand-off. */
@Component
@Profile("payments")
public class PaymentStripeEventPersister {
  private final TransactionalJooqExecutor jooq;
  private final ObjectMapper objectMapper;

  public PaymentStripeEventPersister(TransactionalJooqExecutor jooq, ObjectMapper objectMapper) {
    this.jooq = jooq;
    this.objectMapper = objectMapper;
  }

  public WebhookAcceptance record(PaymentStripeEvent event) {
    return jooq.execute(
        dsl ->
            insert(dsl, event) ? associateAndEnqueue(dsl, event) : retryUnassociated(dsl, event));
  }

  private WebhookAcceptance retryUnassociated(DSLContext dsl, PaymentStripeEvent event) {
    var existing = load(dsl, event.stripeEventId());
    if (!existing.matches(event)) {
      throw new IllegalStateException("Stripe event ID was reused for different provider facts");
    }
    if (existing.paymentId() != null) {
      if (existing.appliedAt() == null) {
        handoff(
            dsl, event.stripeEventId(), requireNonNull(existing.requestId()), existing.paymentId());
      }
      return WebhookAcceptance.DUPLICATE;
    }
    return associateAndEnqueue(dsl, event);
  }

  private WebhookAcceptance associateAndEnqueue(DSLContext dsl, PaymentStripeEvent event) {
    var payment = findMatchingPayment(dsl, event);
    if (payment == null) return WebhookAcceptance.AUDIT_ONLY;
    if (dsl.update(PAYMENT_PROVIDER_EVENT)
            .set(PAYMENT_PROVIDER_EVENT.PAYMENT_ID, payment.id())
            .where(PAYMENT_PROVIDER_EVENT.PROVIDER_EVENT_ID.eq(event.stripeEventId()))
            .and(PAYMENT_PROVIDER_EVENT.PAYMENT_ID.isNull())
            .execute()
        != 1) {
      return WebhookAcceptance.DUPLICATE;
    }
    handoff(dsl, event.stripeEventId(), payment.requestId(), payment.id());
    return WebhookAcceptance.ACCEPTED;
  }

  private boolean insert(DSLContext dsl, PaymentStripeEvent event) {
    return dsl.insertInto(PAYMENT_PROVIDER_EVENT)
            .set(PAYMENT_PROVIDER_EVENT.PROVIDER_EVENT_ID, event.stripeEventId())
            .set(PAYMENT_PROVIDER_EVENT.PAYMENT_ID, (UUID) null)
            .set(PAYMENT_PROVIDER_EVENT.PROVIDER_PAYMENT_ID, event.stripePaymentIntentId())
            .set(PAYMENT_PROVIDER_EVENT.EVENT_TYPE, event.eventType())
            .set(PAYMENT_PROVIDER_EVENT.AMOUNT_MINOR, event.amountMinor())
            .set(PAYMENT_PROVIDER_EVENT.CURRENCY, event.currency().toUpperCase(Locale.ROOT))
            .set(PAYMENT_PROVIDER_EVENT.CANDIDATE_PAYMENT_ID, event.candidatePaymentId())
            .onConflict(PAYMENT_PROVIDER_EVENT.PROVIDER_EVENT_ID)
            .doNothing()
            .execute()
        == 1;
  }

  private RecordedEvent load(DSLContext dsl, String eventId) {
    var row =
        requireNonNull(
            dsl.select(
                    PAYMENT_PROVIDER_EVENT.PAYMENT_ID,
                    PAYMENT_PROVIDER_EVENT.PROVIDER_PAYMENT_ID,
                    PAYMENT_PROVIDER_EVENT.EVENT_TYPE,
                    PAYMENT_PROVIDER_EVENT.AMOUNT_MINOR,
                    PAYMENT_PROVIDER_EVENT.CURRENCY,
                    PAYMENT_PROVIDER_EVENT.CANDIDATE_PAYMENT_ID,
                    PAYMENT_PROVIDER_EVENT.APPLIED_AT,
                    PAYMENT.PAYMENT_REQUEST_ID)
                .from(PAYMENT_PROVIDER_EVENT)
                .leftJoin(PAYMENT)
                .on(PAYMENT.ID.eq(PAYMENT_PROVIDER_EVENT.PAYMENT_ID))
                .where(PAYMENT_PROVIDER_EVENT.PROVIDER_EVENT_ID.eq(eventId))
                .fetchOne(),
            "Duplicate Stripe event must retain its durable record");
    return new RecordedEvent(
        row.get(PAYMENT_PROVIDER_EVENT.PAYMENT_ID),
        row.get(PAYMENT.PAYMENT_REQUEST_ID),
        requireNonNull(row.get(PAYMENT_PROVIDER_EVENT.PROVIDER_PAYMENT_ID)),
        requireNonNull(row.get(PAYMENT_PROVIDER_EVENT.EVENT_TYPE)),
        requireNonNull(row.get(PAYMENT_PROVIDER_EVENT.AMOUNT_MINOR)),
        requireNonNull(row.get(PAYMENT_PROVIDER_EVENT.CURRENCY)).trim(),
        row.get(PAYMENT_PROVIDER_EVENT.CANDIDATE_PAYMENT_ID),
        row.get(PAYMENT_PROVIDER_EVENT.APPLIED_AT));
  }

  private PaymentAssociation findMatchingPayment(DSLContext dsl, PaymentStripeEvent event) {
    if (event.candidatePaymentId() == null) return null;
    var id = event.candidatePaymentId();
    // Lock the request before the payment to preserve the saga's lock order.
    var request =
        dsl.select(PAYMENT_REQUEST.ID)
            .from(PAYMENT_REQUEST)
            .join(PAYMENT)
            .on(PAYMENT.PAYMENT_REQUEST_ID.eq(PAYMENT_REQUEST.ID))
            .where(PAYMENT.ID.eq(id))
            .forUpdate()
            .of(PAYMENT_REQUEST)
            .fetchOne(PAYMENT_REQUEST.ID);
    if (request == null) return null;
    var row =
        dsl.select(
                PAYMENT.ID,
                PAYMENT.PAYMENT_REQUEST_ID,
                PAYMENT_REQUEST.AMOUNT_MINOR,
                PAYMENT_REQUEST.CURRENCY,
                PAYMENT.PROVIDER_PAYMENT_ID,
                PAYMENT.INTENT_CREATION_STATE)
            .from(PAYMENT)
            .join(PAYMENT_REQUEST)
            .on(PAYMENT_REQUEST.ID.eq(PAYMENT.PAYMENT_REQUEST_ID))
            .where(PAYMENT.ID.eq(id))
            .and(PAYMENT.PAYMENT_REQUEST_ID.eq(request))
            .forUpdate()
            .of(PAYMENT)
            .fetchOne();
    if (row == null) return null;
    var recordedIntent = row.get(PAYMENT.PROVIDER_PAYMENT_ID);
    var creation =
        IntentCreationState.valueOf(requireNonNull(row.get(PAYMENT.INTENT_CREATION_STATE)));
    var intentMatches =
        event.stripePaymentIntentId().equals(recordedIntent)
            || (recordedIntent == null && creation.mayHaveUnrecordedProviderIntent());
    if (!event.currency().equalsIgnoreCase(requireNonNull(row.get(PAYMENT_REQUEST.CURRENCY)).trim())
        || row.get(PAYMENT_REQUEST.AMOUNT_MINOR) != event.amountMinor()
        || !intentMatches) return null;
    return new PaymentAssociation(
        requireNonNull(row.get(PAYMENT.ID)), requireNonNull(row.get(PAYMENT.PAYMENT_REQUEST_ID)));
  }

  private void handoff(DSLContext dsl, String eventId, UUID requestId, UUID paymentId) {
    new PaymentStripeWebhookHandoffPersister(dsl, objectMapper)
        .append(requestId, paymentId, eventId);
  }

  private record PaymentAssociation(UUID id, UUID requestId) {}

  private record RecordedEvent(
      UUID paymentId,
      UUID requestId,
      String intentId,
      String type,
      long amount,
      String currency,
      UUID candidateId,
      OffsetDateTime appliedAt) {
    boolean matches(PaymentStripeEvent event) {
      return intentId.equals(event.stripePaymentIntentId())
          && type.equals(event.eventType())
          && amount == event.amountMinor()
          && currency.equalsIgnoreCase(event.currency())
          && Objects.equals(candidateId, event.candidatePaymentId());
    }
  }
}
