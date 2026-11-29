package com.theok.kra.app.payment;

import static com.theok.kra.shell.payment.generated.jooq.Tables.PAYMENT;
import static org.junit.jupiter.api.Assertions.assertEquals;

import com.theok.kra.app.testsupport.infrastructure.PostgresFixture;
import com.theok.kra.app.testsupport.payment.PaymentWorkflowPersistenceTestSupport;
import com.theok.kra.app.testsupport.payment.PaymentWorkflowStripeFake;
import java.sql.DriverManager;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;

/** Verifies the request-first fence around reconciliation racing payment registration. */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class PaymentReconciliationConcurrencyIntegrationTest
    extends PaymentWorkflowPersistenceTestSupport {
  @Test
  void reconciliationObservesPaymentRegisteredWhileWaitingOnRequestLock() throws Exception {
    var request = acceptPaymentRequest();
    var paymentId = UUID.randomUUID();
    var lockHeld = new CountDownLatch(1);
    var registerPayment = new CountDownLatch(1);
    try (var executor = Executors.newVirtualThreadPerTaskExecutor()) {
      var registration =
          executor.submit(
              () -> {
                try (var connection =
                    DriverManager.getConnection(
                        PostgresFixture.jdbcUrl(fixture.postgres()),
                        PostgresFixture.MIGRATOR_USER,
                        PostgresFixture.MIGRATOR_PASSWORD)) {
                  connection.setAutoCommit(false);
                  try {
                    try (var statement =
                        connection.prepareStatement(
                            "SELECT 1 FROM kra.payment_request WHERE id = ? FOR UPDATE")) {
                      statement.setObject(1, request.paymentRequestId());
                      statement.executeQuery();
                    }
                    lockHeld.countDown();
                    if (!registerPayment.await(10, TimeUnit.SECONDS))
                      throw new IllegalStateException("Registration not released");
                    try (var statement =
                        connection.prepareStatement(
                            "INSERT INTO kra.payment (id, payment_request_id, status, intent_creation_state) VALUES (?, ?, 'REQUESTED', 'NOT_STARTED')")) {
                      statement.setObject(1, paymentId);
                      statement.setObject(2, request.paymentRequestId());
                      statement.executeUpdate();
                    }
                    try (var statement =
                        connection.prepareStatement(
                            "UPDATE kra.payment_request SET status = 'CREATING_PROVIDER_INTENT' WHERE id = ?")) {
                      statement.setObject(1, request.paymentRequestId());
                      statement.executeUpdate();
                    }
                    connection.commit();
                  } catch (Exception failure) {
                    connection.rollback();
                    throw failure;
                  }
                }
                return null;
              });
      if (!lockHeld.await(10, TimeUnit.SECONDS))
        throw new IllegalStateException("Request lock not held");
      var reconciliation =
          executor.submit(
              () -> {
                workflowOperations(new PaymentWorkflowStripeFake().client())
                    .requireReconciliation(
                        request.paymentRequestId(), "temporary activity failure");
                return null;
              });
      Thread.sleep(200);
      registerPayment.countDown();
      registration.get(10, TimeUnit.SECONDS);
      reconciliation.get(10, TimeUnit.SECONDS);
    }

    assertEquals(
        true,
        fixture
            .jooq()
            .execute(
                dsl ->
                    dsl.select(PAYMENT.RECONCILIATION_REQUIRED)
                        .from(PAYMENT)
                        .where(PAYMENT.ID.eq(paymentId))
                        .fetchSingle(PAYMENT.RECONCILIATION_REQUIRED)));
    assertEquals(
        "RECONCILING_PROVIDER_STATE",
        fixture.database().paymentRequestStatus(request.paymentRequestId()));
  }
}
