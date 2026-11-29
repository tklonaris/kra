package com.theok.kra.app.testsupport.payment;

import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import com.stripe.StripeClient;
import com.theok.kra.core.payment.dto.PaymentRequestAcceptance;
import com.theok.kra.shell.payment.commands.PaymentCommands;
import com.theok.kra.shell.payment.commands.SubmitPaymentRequestResult;
import com.theok.kra.shell.payment.crypto.ClientSecretCipher;
import com.theok.kra.shell.payment.workflow.operations.PaymentIntentCreationOperations;
import com.theok.kra.shell.payment.workflow.operations.PaymentLifecycleReconciliationOperations;
import com.theok.kra.shell.payment.workflow.operations.PaymentUncertainIntentRecoveryOperations;
import com.theok.kra.shell.payment.workflow.operations.PaymentWebhookRecoveryOperations;
import com.theok.kra.shell.payment.workflow.operations.PaymentWorkflowActivityOperations;
import com.theok.kra.shell.payment.workflow.stripe.StripePaymentGateway;
import java.util.UUID;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.testcontainers.DockerClientFactory;

public abstract class PaymentApplicationIntegrationTestSupport {
  protected final PaymentApplicationFixture fixture = new PaymentApplicationFixture();

  @BeforeAll
  void startApplication() throws Exception {
    assumeTrue(
        DockerClientFactory.instance().isDockerAvailable(),
        "requires Docker for PostgreSQL Testcontainers");
    fixture.start();
  }

  @AfterAll
  void stopApplication() {
    fixture.close();
  }

  @BeforeEach
  void resetDatabase() throws Exception {
    fixture.database().reset();
  }

  protected PaymentRequestAcceptance acceptPaymentRequest() {
    return requireAccepted(
        fixture
            .commands()
            .submitRequest(
                new PaymentCommands.SubmitRequestSpec(
                    fixture.paymentOwner(), UUID.randomUUID(), UUID.randomUUID(), 100, "AUD")));
  }

  protected PaymentRequestAcceptance requireAccepted(SubmitPaymentRequestResult result) {
    return assertInstanceOf(SubmitPaymentRequestResult.Accepted.class, result).paymentRequest();
  }

  protected RegisteredPayment registerPaymentForTest() {
    var accepted = acceptPaymentRequest();
    return new RegisteredPayment(
        accepted.paymentRequestId(), registerPayment(accepted.paymentRequestId()));
  }

  protected UUID registerPayment(UUID requestId) {
    return fixture
        .workflowTransactions()
        .transaction(tx -> java.util.Objects.requireNonNull(tx.registerPayment(requestId)));
  }

  protected PaymentWorkflowActivityOperations workflowOperations(StripeClient stripeClient) {
    var workflow = fixture.workflowTransactions();
    var stripe = new StripePaymentGateway(stripeClient);
    var cipher = new ClientSecretCipher(new byte[32]);
    var lifecycle = new PaymentLifecycleReconciliationOperations(workflow, stripe);
    var recovery = new PaymentUncertainIntentRecoveryOperations(workflow, stripe, cipher);
    var creation =
        new PaymentIntentCreationOperations(workflow, stripe, cipher, lifecycle, recovery);
    var webhook = new PaymentWebhookRecoveryOperations(workflow, lifecycle, recovery);
    return new PaymentWorkflowActivityOperations(
        workflow, creation, webhook, lifecycle, fixture.eventPersister());
  }

  protected PaymentLifecycleReconciliationOperations lifecycleOperations(
      StripeClient stripeClient) {
    return new PaymentLifecycleReconciliationOperations(
        fixture.workflowTransactions(), new StripePaymentGateway(stripeClient));
  }

  protected record RegisteredPayment(UUID paymentRequestId, UUID paymentId) {}
}
