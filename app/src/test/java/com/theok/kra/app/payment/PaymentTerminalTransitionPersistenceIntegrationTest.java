package com.theok.kra.app.payment;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import com.theok.kra.app.testsupport.payment.PaymentWorkflowPersistenceTestSupport;
import com.theok.kra.core.payment.domain.PaymentStatus;
import com.theok.kra.core.payment.domain.TerminalReason;
import com.theok.kra.shell.payment.persistence.coordination.PaymentStatusTransition;
import com.theok.kra.shell.payment.persistence.lifecycle.PaymentLifecycleEventType;
import java.util.concurrent.Executors;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;

/** Covers atomic, idempotent terminal payment transitions and outbox records. */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class PaymentTerminalTransitionPersistenceIntegrationTest
    extends PaymentWorkflowPersistenceTestSupport {
  @Test
  void workflowTransactionRollsBackTerminalTransitionAndOutbox() {
    var payment = registerPaymentWithKnownIntent();
    assertThrows(
        IllegalStateException.class,
        () ->
            fixture
                .workflowTransactions()
                .transaction(
                    tx -> {
                      updatePaymentStatus(
                          tx,
                          payment.paymentId(),
                          PaymentStatus.REQUESTED,
                          PaymentStatus.SUCCEEDED);
                      throw new IllegalStateException("force rollback after terminal transition");
                    }));
    assertEquals(PaymentStatus.REQUESTED.name(), paymentStatus(payment.paymentId()));
    assertEquals(0, fixture.database().outboxCount(payment.paymentId(), "PaymentSucceeded"));
  }

  @Test
  void terminalOutboxConflictRollsBackPaymentState() {
    var payment = registerPaymentWithKnownIntent();
    fixture
        .database()
        .insertTerminalOutbox(payment.paymentRequestId(), payment.paymentId(), "PaymentSucceeded");
    assertThrows(
        Exception.class,
        () ->
            fixture
                .workflowTransactions()
                .transaction(
                    tx -> {
                      assertEquals(
                          new PaymentStatusTransition.Updated(),
                          updatePaymentStatus(
                              tx,
                              payment.paymentId(),
                              PaymentStatus.REQUESTED,
                              PaymentStatus.SUCCEEDED));
                      return null;
                    }));
    assertEquals(PaymentStatus.REQUESTED.name(), paymentStatus(payment.paymentId()));
    assertEquals(1, fixture.database().outboxCount(payment.paymentId(), "PaymentSucceeded"));
  }

  @Test
  void matchingTerminalTransitionIsIdempotentWithoutDuplicateOutbox() {
    var payment = registerPaymentWithKnownIntent();
    fixture
        .workflowTransactions()
        .transaction(
            tx -> {
              assertEquals(
                  new PaymentStatusTransition.Updated(),
                  updatePaymentStatus(
                      tx, payment.paymentId(), PaymentStatus.REQUESTED, PaymentStatus.SUCCEEDED));
              return null;
            });
    var retry =
        fixture
            .workflowTransactions()
            .transaction(
                tx ->
                    updatePaymentStatus(
                        tx, payment.paymentId(), PaymentStatus.REQUESTED, PaymentStatus.SUCCEEDED));
    var conflict =
        fixture
            .workflowTransactions()
            .transaction(
                tx ->
                    updatePaymentStatus(
                        tx,
                        payment.paymentId(),
                        PaymentStatus.REQUESTED,
                        PaymentStatus.CANCELLED,
                        TerminalReason.PROVIDER_CANCELLED));
    assertEquals(new PaymentStatusTransition.MatchingTerminalOutcome(), retry);
    assertEquals(
        new PaymentStatusTransition.ConflictingTerminalOutcome(
            PaymentStatus.SUCCEEDED, PaymentStatus.CANCELLED),
        conflict);
    assertEquals(1, fixture.database().outboxCount(payment.paymentId(), "PaymentSucceeded"));
    assertEquals(
        1,
        fixture
            .database()
            .lifecycleEventCount(payment.paymentId(), PaymentLifecycleEventType.STATUS_CHANGED));
  }

  @Test
  void concurrentTerminalTransitionsAppendOneOutboxEvent() throws Exception {
    var payment = registerPaymentWithKnownIntent();
    try (var executor = Executors.newVirtualThreadPerTaskExecutor()) {
      var first =
          executor.submit(
              () ->
                  fixture
                      .workflowTransactions()
                      .transaction(
                          tx ->
                              updatePaymentStatus(
                                  tx,
                                  payment.paymentId(),
                                  PaymentStatus.REQUESTED,
                                  PaymentStatus.SUCCEEDED)));
      var second =
          executor.submit(
              () ->
                  fixture
                      .workflowTransactions()
                      .transaction(
                          tx ->
                              updatePaymentStatus(
                                  tx,
                                  payment.paymentId(),
                                  PaymentStatus.REQUESTED,
                                  PaymentStatus.SUCCEEDED)));
      var a = first.get();
      var b = second.get();
      assertEquals(
          1,
          java.util.stream.Stream.of(a, b)
              .filter(new PaymentStatusTransition.Updated()::equals)
              .count());
      assertEquals(
          1,
          java.util.stream.Stream.of(a, b)
              .filter(new PaymentStatusTransition.MatchingTerminalOutcome()::equals)
              .count());
    }
    assertEquals(1, fixture.database().outboxCount(payment.paymentId(), "PaymentSucceeded"));
  }
}
