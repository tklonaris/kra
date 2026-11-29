package com.theok.kra.app.payment;

import static com.theok.kra.shell.payment.generated.jooq.Tables.PAYMENT;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import com.theok.kra.app.testsupport.infrastructure.PostgresFixture;
import com.theok.kra.app.testsupport.payment.PaymentWorkflowPersistenceTestSupport;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.time.OffsetDateTime;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;

/** Verifies PostgreSQL constraints and least-privilege grants owned by payment migrations. */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class PaymentSchemaConstraintsIntegrationTest extends PaymentWorkflowPersistenceTestSupport {
  @Test
  void databaseRejectsContradictoryIntentStates() {
    var payment = registerPaymentForTest();
    assertThrows(
        Exception.class,
        () ->
            fixture
                .jooq()
                .execute(
                    dsl ->
                        dsl.update(PAYMENT)
                            .set(PAYMENT.INTENT_CREATION_STATE, "KNOWN")
                            .set(PAYMENT.CREATION_OPERATION_ID, UUID.randomUUID())
                            .set(PAYMENT.PROVIDER_IDEMPOTENCY_KEY, "known-intent-key")
                            .where(PAYMENT.ID.eq(payment.paymentId()))
                            .execute()));
    assertThrows(
        Exception.class,
        () ->
            fixture
                .jooq()
                .execute(
                    dsl ->
                        dsl.update(PAYMENT)
                            .set(PAYMENT.PROVIDER_PAYMENT_ID, "pi_test")
                            .where(PAYMENT.ID.eq(payment.paymentId()))
                            .execute()));
    for (var status : new String[] {"AWAITING_CUSTOMER", "PROCESSING", "SUCCEEDED"}) {
      assertThrows(
          Exception.class,
          () ->
              fixture
                  .jooq()
                  .execute(
                      dsl ->
                          dsl.update(PAYMENT)
                              .set(PAYMENT.STATUS, status)
                              .where(PAYMENT.ID.eq(payment.paymentId()))
                              .execute()));
    }
  }

  @Test
  void databaseRejectsPartialEncryptedClientSecret() {
    var payment = registerPaymentForTest();
    assertThrows(
        Exception.class,
        () ->
            fixture
                .jooq()
                .execute(
                    dsl ->
                        dsl.update(PAYMENT)
                            .set(PAYMENT.CLIENT_SECRET_NONCE, new byte[] {1})
                            .where(PAYMENT.ID.eq(payment.paymentId()))
                            .execute()));
  }

  @Test
  void uncertainCreationRequiresDurableRecoveryFacts() {
    var payment = registerPaymentForTest();
    assertThrows(
        Exception.class,
        () ->
            fixture
                .jooq()
                .execute(
                    dsl ->
                        dsl.update(PAYMENT)
                            .set(PAYMENT.INTENT_CREATION_STATE, "UNCERTAIN")
                            .set(PAYMENT.CREATION_OPERATION_ID, UUID.randomUUID())
                            .set(PAYMENT.PROVIDER_IDEMPOTENCY_KEY, "uncertain-key")
                            .set(PAYMENT.CREATION_REQUEST_FINGERPRINT, "100:AUD:automatic-card")
                            .set(PAYMENT.CREATION_ATTEMPTED_AT, OffsetDateTime.now())
                            .set(PAYMENT.RECONCILIATION_REQUIRED, false)
                            .where(PAYMENT.ID.eq(payment.paymentId()))
                            .execute()));
  }

  @Test
  void terminalReconciliationMustAgreeWithPaymentOutcome() {
    var payment = registerPaymentWithKnownIntent();
    assertThrows(
        Exception.class,
        () ->
            fixture
                .jooq()
                .execute(
                    dsl ->
                        dsl.update(PAYMENT)
                            .set(PAYMENT.STATUS, "SUCCEEDED")
                            .set(PAYMENT.RECONCILIATION_REQUIRED, true)
                            .set(PAYMENT.RECONCILIATION_REASON, "must not survive success")
                            .where(PAYMENT.ID.eq(payment.paymentId()))
                            .execute()));
    assertThrows(
        Exception.class,
        () ->
            fixture
                .jooq()
                .execute(
                    dsl ->
                        dsl.update(PAYMENT)
                            .set(PAYMENT.STATUS, "CANCELLED")
                            .set(PAYMENT.TERMINAL_REASON, "CAUSE_UNDETERMINED")
                            .set(PAYMENT.RECONCILIATION_REQUIRED, false)
                            .set(PAYMENT.RECONCILIATION_REASON, (String) null)
                            .where(PAYMENT.ID.eq(payment.paymentId()))
                            .execute()));
  }

  @Test
  void providerEventMustReferenceExistingPayment() throws SQLException {
    try (var connection = appConnection();
        var statement =
            connection.prepareStatement(
                """
             INSERT INTO kra.payment_provider_event
                 (provider_event_id, payment_id, provider_payment_id, event_type)
             VALUES (?, ?, ?, ?)
             """)) {
      statement.setString(1, "evt_test_" + UUID.randomUUID());
      statement.setObject(2, UUID.randomUUID());
      statement.setString(3, "pi_test_" + UUID.randomUUID());
      statement.setString(4, "payment_intent.succeeded");
      assertThrows(SQLException.class, statement::executeUpdate);
    }
  }

  @Test
  void webhookDeliveryCannotReferenceAnotherPayment() throws SQLException {
    var providerPayment = registerPaymentForTest();
    var consumerPayment = registerPaymentForTest();
    var stripeEventId = "evt_test_" + UUID.randomUUID();
    try (var connection = appConnection()) {
      try (var statement =
          connection.prepareStatement(
              """
          INSERT INTO kra.payment_provider_event
              (provider_event_id, payment_id, provider_payment_id, event_type)
          VALUES (?, ?, ?, ?)
          """)) {
        statement.setString(1, stripeEventId);
        statement.setObject(2, providerPayment.paymentId());
        statement.setString(3, "pi_test_" + UUID.randomUUID());
        statement.setString(4, "payment_intent.succeeded");
        assertEquals(1, statement.executeUpdate());
      }
      try (var statement =
          connection.prepareStatement(
              """
          INSERT INTO kra.payment_consumer_event
              (event_id, delivery_status, attempts, payment_request_id, payment_id, event_type, provider_event_id)
          VALUES (?, 'PENDING', 1, ?, ?, 'PaymentWebhookReceived', ?)
          """)) {
        statement.setObject(1, UUID.randomUUID());
        statement.setObject(2, consumerPayment.paymentRequestId());
        statement.setObject(3, consumerPayment.paymentId());
        statement.setString(4, stripeEventId);
        assertThrows(SQLException.class, statement::executeUpdate);
      }
    }
  }

  private java.sql.Connection appConnection() throws SQLException {
    return DriverManager.getConnection(
        PostgresFixture.jdbcUrl(fixture.postgres()),
        PostgresFixture.APP_USER,
        PostgresFixture.APP_PASSWORD);
  }
}
