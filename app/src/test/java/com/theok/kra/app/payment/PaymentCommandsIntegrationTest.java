package com.theok.kra.app.payment;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.theok.kra.app.testsupport.payment.PaymentDatabaseFixture.PaymentRequestLifecycleTransition;
import com.theok.kra.app.testsupport.payment.PaymentWorkflowPersistenceTestSupport;
import com.theok.kra.app.testsupport.payment.PaymentWorkflowStripeFake;
import com.theok.kra.core.payment.domain.PaymentRequestRetryResult;
import com.theok.kra.core.payment.domain.PaymentRequestStatus;
import com.theok.kra.core.payment.domain.PaymentStatus;
import com.theok.kra.core.payment.domain.TerminalReason;
import com.theok.kra.shell.payment.commands.CancelPaymentResult;
import com.theok.kra.shell.payment.commands.PaymentCommands;
import com.theok.kra.shell.payment.persistence.coordination.PaymentStatusTransition;
import com.theok.kra.shell.payment.persistence.lifecycle.PaymentLifecycleEventType;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;

/** Verifies request commands and their transactional request/payment outcomes. */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class PaymentCommandsIntegrationTest extends PaymentWorkflowPersistenceTestSupport {
  @Test
  void creationIsIdempotentAndEmitsOneWorkflowEvent() {
    var request = submitSpec();
    var first = fixture.commands().submitRequest(request);
    assertEquals(first, fixture.commands().submitRequest(request));
    var requestId = requireAccepted(first).paymentRequestId();
    assertEquals(
        1, fixture.database().paymentRequestOutboxCount(requestId, "PaymentRequestAccepted"));
    assertEquals(1, fixture.database().paymentRequestLifecycleEventCount(requestId, "ACCEPTED"));
  }

  @Test
  void creationRetryReturnsAcceptedOutcomeAfterPaymentRegistration() {
    var request = submitSpec();
    var accepted = fixture.commands().submitRequest(request);
    var paymentId = registerPayment(requireAccepted(accepted).paymentRequestId());
    assertEquals(accepted, fixture.commands().submitRequest(request));
    assertEquals(
        1,
        fixture
            .database()
            .lifecycleEventCount(paymentId, PaymentLifecycleEventType.PAYMENT_CREATED));
  }

  @Test
  void cancellationIsIdempotentAndDistinguishesTerminalAndMissingRequests() {
    var payment = registerPaymentForTest();
    assertEquals(
        new CancelPaymentResult.Requested(),
        fixture.commands().cancel(fixture.paymentOwner(), payment.paymentRequestId()));
    assertEquals(
        new CancelPaymentResult.AlreadyRequested(),
        fixture.commands().cancel(fixture.paymentOwner(), payment.paymentRequestId()));
    assertEquals(
        1,
        fixture
            .database()
            .paymentRequestOutboxCount(payment.paymentRequestId(), "PaymentCancellationRequested"));
    assertEquals(
        1,
        fixture
            .database()
            .paymentRequestLifecycleEventCount(
                payment.paymentRequestId(), "CANCELLATION_REQUESTED"));
    assertEquals(
        PaymentRequestStatus.RECONCILING_CANCELLATION.name(),
        fixture.database().paymentRequestStatus(payment.paymentRequestId()));
    assertEquals(
        new PaymentRequestLifecycleTransition(
            PaymentRequestStatus.CREATING_PROVIDER_INTENT.name(),
            PaymentRequestStatus.RECONCILING_CANCELLATION.name(),
            "CUSTOMER_CANCELLED"),
        fixture
            .database()
            .paymentRequestLifecycleTransition(
                payment.paymentRequestId(), "CANCELLATION_REQUESTED"));

    var terminal = registerPaymentWithKnownIntent();
    fixture
        .workflowTransactions()
        .transaction(
            tx -> {
              assertEquals(
                  new PaymentStatusTransition.Updated(),
                  updatePaymentStatus(
                      tx, terminal.paymentId(), PaymentStatus.REQUESTED, PaymentStatus.SUCCEEDED));
              return null;
            });
    assertEquals(
        new CancelPaymentResult.Terminal(),
        fixture.commands().cancel(fixture.paymentOwner(), terminal.paymentRequestId()));
    assertEquals(
        new CancelPaymentResult.NotFound(),
        fixture.commands().cancel(fixture.paymentOwner(), UUID.randomUUID()));
  }

  @Test
  void cancellationAndCreationClaimsRaceThroughRequestLock() throws Exception {
    for (var attempt = 0; attempt < 5; attempt++) {
      var payment = registerPaymentForTest();
      var start = new CountDownLatch(1);
      try (var executor = Executors.newVirtualThreadPerTaskExecutor()) {
        var cancellation =
            executor.submit(
                () -> {
                  start.await();
                  return fixture
                      .commands()
                      .cancel(fixture.paymentOwner(), payment.paymentRequestId());
                });
        var claim =
            executor.submit(
                () -> {
                  start.await();
                  return fixture
                      .workflowTransactions()
                      .transaction(
                          tx ->
                              tx.claimIntentCreation(
                                  payment.paymentId(),
                                  UUID.randomUUID(),
                                  "claim-key-" + UUID.randomUUID(),
                                  "100:AUD:automatic-card"));
                });
        start.countDown();
        assertEquals(new CancelPaymentResult.Requested(), cancellation.get());
        claim.get();
      }
      assertEquals(
          PaymentRequestStatus.RECONCILING_CANCELLATION.name(),
          fixture.database().paymentRequestStatus(payment.paymentRequestId()));
    }
  }

  @Test
  void requestOnlyActivityFailuresBecomeRetryableWithoutPayment() throws Exception {
    var request = acceptPaymentRequest();
    var fake = new PaymentWorkflowStripeFake();
    var control =
        workflowOperations(fake.client())
            .requireReconciliation(request.paymentRequestId(), "registration retries exhausted");
    workflowOperations(fake.client())
        .markOperationalFailure(request.paymentRequestId(), "registration retries exhausted");
    assertTrue(control.complete());
    assertEquals(0, fixture.database().paymentCount(request.paymentRequestId()));
    assertEquals(
        PaymentRequestStatus.FAILED.name(),
        fixture.database().paymentRequestStatus(request.paymentRequestId()));
    assertEquals(
        1,
        fixture
            .database()
            .paymentRequestLifecycleEventCount(request.paymentRequestId(), "OPERATIONAL_FAILURE"));
    assertEquals(
        PaymentRequestRetryResult.ACCEPTED,
        fixture
            .commands()
            .retry(
                request.paymentRequestId(),
                "payment-operator",
                "registration dependency restored"));
    registerPayment(request.paymentRequestId());
    assertEquals(1, fixture.database().paymentCount(request.paymentRequestId()));
  }

  @Test
  void failedRequestWithoutPaymentCanStillBeCancelled() throws Exception {
    var request = acceptPaymentRequest();
    workflowOperations(new PaymentWorkflowStripeFake().client())
        .markOperationalFailure(request.paymentRequestId(), "registration retries exhausted");
    assertEquals(
        new CancelPaymentResult.Requested(),
        fixture.commands().cancel(fixture.paymentOwner(), request.paymentRequestId()));
    assertEquals(0, fixture.database().paymentCount(request.paymentRequestId()));
    assertEquals(
        PaymentRequestStatus.CANCELLED.name(),
        fixture.database().paymentRequestStatus(request.paymentRequestId()));
  }

  @Test
  void cancellingFailedRequestWithTerminalPaymentRemainsTerminal() {
    for (var status : new PaymentStatus[] {PaymentStatus.SUCCEEDED, PaymentStatus.CANCELLED}) {
      var payment = registerPaymentWithKnownIntent();
      fixture
          .workflowTransactions()
          .transaction(
              tx -> {
                updatePaymentStatus(
                    tx,
                    payment.paymentId(),
                    PaymentStatus.REQUESTED,
                    status,
                    status == PaymentStatus.CANCELLED ? TerminalReason.PROVIDER_CANCELLED : null);
                tx.markOperationalFailure(payment.paymentId(), "post-terminal operational failure");
                return null;
              });
      assertEquals(
          new CancelPaymentResult.Terminal(),
          fixture.commands().cancel(fixture.paymentOwner(), payment.paymentRequestId()));
      assertEquals(
          PaymentRequestStatus.FAILED.name(),
          fixture.database().paymentRequestStatus(payment.paymentRequestId()));
      assertEquals(
          0,
          fixture
              .database()
              .paymentRequestOutboxCount(
                  payment.paymentRequestId(), "PaymentCancellationRequested"));
    }
  }

  private PaymentCommands.SubmitRequestSpec submitSpec() {
    return new PaymentCommands.SubmitRequestSpec(
        fixture.paymentOwner(), UUID.randomUUID(), UUID.randomUUID(), 100, "AUD");
  }
}
