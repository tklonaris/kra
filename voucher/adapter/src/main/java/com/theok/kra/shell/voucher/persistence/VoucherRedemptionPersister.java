package com.theok.kra.shell.voucher.persistence;

import static com.theok.kra.shell.voucher.generated.jooq.Tables.VOUCHER;
import static com.theok.kra.shell.voucher.generated.jooq.Tables.VOUCHER_CLAIM;
import static com.theok.kra.shell.voucher.generated.jooq.Tables.VOUCHER_OUTBOX;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.theok.kra.core.voucher.domain.RedemptionOutcome;
import com.theok.kra.core.voucher.domain.RedemptionStatus;
import com.theok.kra.core.voucher.domain.RejectionReason;
import com.theok.kra.platform.database.TransactionalJooqExecutor;
import java.util.UUID;
import org.jooq.DSLContext;
import org.springframework.stereotype.Component;

/** PostgreSQL implementation of the one atomic redemption operation. */
@Component
public class VoucherRedemptionPersister {
  private static final String PENDING = "PENDING";
  private static final String SUCCEEDED = "SUCCEEDED";
  private static final String REJECTED = "REJECTED";
  private static final String VOUCHER_REDEEMED = "VoucherRedeemed";

  private final TransactionalJooqExecutor jooq;
  private final ObjectMapper objectMapper;

  public VoucherRedemptionPersister(TransactionalJooqExecutor jooq, ObjectMapper objectMapper) {
    this.jooq = jooq;
    this.objectMapper = objectMapper;
  }

  public RedemptionOutcome redeemAtomically(UUID requestId, UUID voucherId) {
    return jooq.execute(
        dsl -> {
          var attempt = new RedemptionAttempt(requestId, voucherId);
          var inserted =
              dsl.insertInto(VOUCHER_CLAIM)
                  .set(VOUCHER_CLAIM.REQUEST_ID, attempt.requestId())
                  .set(VOUCHER_CLAIM.VOUCHER_ID, attempt.voucherId())
                  .set(VOUCHER_CLAIM.STATUS, PENDING)
                  .onConflict(VOUCHER_CLAIM.REQUEST_ID)
                  .doNothing()
                  .execute();
          return inserted == 0
              ? loadRecordedOutcome(dsl, attempt)
              : redeemRegisteredClaim(dsl, attempt);
        });
  }

  private RedemptionOutcome redeemRegisteredClaim(DSLContext dsl, RedemptionAttempt attempt) {
    var updated =
        dsl.update(VOUCHER)
            .set(VOUCHER.REMAINING, VOUCHER.REMAINING.sub(1))
            .where(VOUCHER.ID.eq(attempt.voucherId()))
            .and(VOUCHER.REMAINING.gt(0))
            .execute();

    var outcome =
        updated == 1
            ? new RedemptionOutcome(
                attempt.requestId(), attempt.voucherId(), RedemptionStatus.SUCCEEDED)
            : new RedemptionOutcome(
                attempt.requestId(),
                attempt.voucherId(),
                RedemptionStatus.REJECTED,
                voucherExists(dsl, attempt.voucherId())
                    ? RejectionReason.CAPACITY_EXHAUSTED
                    : RejectionReason.VOUCHER_NOT_FOUND);
    persistOutcome(dsl, outcome);
    if (outcome.status() == RedemptionStatus.SUCCEEDED) {
      insertOutboxEvent(dsl, outcome);
    }
    return outcome;
  }

  private RedemptionOutcome loadRecordedOutcome(DSLContext dsl, RedemptionAttempt attempt) {
    var existing =
        dsl.select(VOUCHER_CLAIM.VOUCHER_ID, VOUCHER_CLAIM.STATUS, VOUCHER_CLAIM.REJECTION_REASON)
            .from(VOUCHER_CLAIM)
            .where(VOUCHER_CLAIM.REQUEST_ID.eq(attempt.requestId()))
            .fetchSingle();
    if (!attempt.voucherId().equals(existing.get(VOUCHER_CLAIM.VOUCHER_ID))) {
      return new RedemptionOutcome(
          attempt.requestId(),
          attempt.voucherId(),
          RedemptionStatus.REJECTED,
          RejectionReason.IDEMPOTENCY_CONFLICT);
    }
    return switch (existing.get(VOUCHER_CLAIM.STATUS)) {
      case SUCCEEDED ->
          new RedemptionOutcome(
              attempt.requestId(), attempt.voucherId(), RedemptionStatus.SUCCEEDED);
      case REJECTED ->
          new RedemptionOutcome(
              attempt.requestId(),
              attempt.voucherId(),
              RedemptionStatus.REJECTED,
              RejectionReason.valueOf(existing.get(VOUCHER_CLAIM.REJECTION_REASON)));
      case PENDING ->
          throw new IllegalStateException("A committed voucher claim cannot remain pending");
      default -> throw new IllegalStateException("Unknown voucher claim status");
    };
  }

  private boolean voucherExists(DSLContext dsl, UUID voucherId) {
    return dsl.fetchExists(dsl.selectFrom(VOUCHER).where(VOUCHER.ID.eq(voucherId)));
  }

  private void persistOutcome(DSLContext dsl, RedemptionOutcome outcome) {
    var updated =
        switch (outcome.status()) {
          case SUCCEEDED ->
              dsl.update(VOUCHER_CLAIM)
                  .set(VOUCHER_CLAIM.STATUS, SUCCEEDED)
                  .where(VOUCHER_CLAIM.REQUEST_ID.eq(outcome.requestId()))
                  .execute();
          case REJECTED ->
              dsl.update(VOUCHER_CLAIM)
                  .set(VOUCHER_CLAIM.STATUS, REJECTED)
                  .set(VOUCHER_CLAIM.REJECTION_REASON, outcome.rejectionReason().name())
                  .where(VOUCHER_CLAIM.REQUEST_ID.eq(outcome.requestId()))
                  .execute();
        };
    if (updated != 1) {
      throw new IllegalStateException("Voucher claim finalisation must update one row");
    }
  }

  private void insertOutboxEvent(DSLContext dsl, RedemptionOutcome outcome) {
    var eventId = UUID.randomUUID();
    var payload =
        objectMapper
            .createObjectNode()
            .put("eventId", eventId.toString())
            .put("voucherId", outcome.voucherId().toString())
            .put("requestId", outcome.requestId().toString())
            .put("eventType", VOUCHER_REDEEMED);
    dsl.insertInto(VOUCHER_OUTBOX)
        .set(VOUCHER_OUTBOX.EVENT_ID, eventId)
        .set(VOUCHER_OUTBOX.AGGREGATE_ID, outcome.voucherId())
        .set(VOUCHER_OUTBOX.AGGREGATE_TYPE, "voucher")
        .set(VOUCHER_OUTBOX.EVENT_TYPE, VOUCHER_REDEEMED)
        .set(VOUCHER_OUTBOX.PAYLOAD, payload)
        .execute();
  }

  private record RedemptionAttempt(UUID requestId, UUID voucherId) {}
}
