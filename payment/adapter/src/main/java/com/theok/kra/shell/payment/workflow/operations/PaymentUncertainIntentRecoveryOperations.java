package com.theok.kra.shell.payment.workflow.operations;

import static com.theok.kra.shell.payment.workflow.operations.StripePaymentIntentVerification.matchesKnownPayment;
import static java.util.Objects.requireNonNull;

import com.stripe.exception.StripeException;
import com.theok.kra.core.payment.domain.PaymentStatusChange;
import com.theok.kra.core.payment.domain.PaymentStatusTransitions;
import com.theok.kra.shell.payment.crypto.ClientSecretCipher;
import com.theok.kra.shell.payment.persistence.coordination.PaymentWorkflowPersister;
import com.theok.kra.shell.payment.persistence.coordination.PaymentWorkflowState;
import com.theok.kra.shell.payment.workflow.operations.lifecycle.PaymentProviderStatePersistenceFailure;
import com.theok.kra.shell.payment.workflow.stripe.StripePaymentGateway;
import java.util.UUID;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Component;

/** Recovers one unrecorded Stripe intent from an associated verified provider event. */
@Component
@Profile("payments")
public class PaymentUncertainIntentRecoveryOperations {
  private final PaymentWorkflowPersister workflow;
  private final StripePaymentGateway stripe;
  private final ClientSecretCipher cipher;

  public PaymentUncertainIntentRecoveryOperations(
      PaymentWorkflowPersister workflow, StripePaymentGateway stripe, ClientSecretCipher cipher) {
    this.workflow = workflow;
    this.stripe = stripe;
    this.cipher = cipher;
  }

  public void recoverFromWebhook(UUID paymentId, UUID consumerId) throws StripeException {
    var recovery =
        workflow.transaction(
            tx -> {
              var payment = tx.load(paymentId);
              if (payment == null || !payment.mayRecoverUncertainProviderIntent()) return null;
              var intentId = tx.findWebhookStripePaymentIntentId(paymentId, consumerId);
              return intentId == null
                  ? null
                  : new IntentRecovery(
                      payment, intentId, PaymentStatusTransitions.intentCreated(payment.status()));
            });
    if (recovery != null) recover(paymentId, recovery);
  }

  public RecoveredProviderIntent recoverFromDurableWebhook(UUID paymentId) throws StripeException {
    var recovery =
        workflow.transaction(
            tx -> {
              var payment = tx.load(paymentId);
              if (payment == null || !payment.mayRecoverUncertainProviderIntent()) return null;
              var event = tx.loadUnappliedStripePaymentIntent(paymentId);
              return event == null
                  ? null
                  : new IntentRecovery(
                      payment,
                      event.stripePaymentIntentId(),
                      PaymentStatusTransitions.intentCreated(payment.status()),
                      event.stripeEventId());
            });
    return recovery == null ? null : recover(paymentId, recovery);
  }

  private RecoveredProviderIntent recover(UUID paymentId, IntentRecovery recovery)
      throws StripeException {
    var intent = stripe.retrieve(recovery.intentId());
    if (!matchesKnownPayment(intent, recovery.intentId(), recovery.payment())) {
      throw new IllegalStateException(
          "Verified provider event does not match payment " + paymentId);
    }
    var envelope =
        cipher.encrypt(
            paymentId.toString(),
            requireNonNull(
                intent.getClientSecret(), "Recovered Stripe intent must expose a client secret"));
    final boolean attached;
    try {
      attached =
          workflow.transaction(
              tx ->
                  tx.recoverCreatedIntent(
                      paymentId, recovery.intentId(), envelope, recovery.change()));
    } catch (Exception failure) {
      throw new PaymentProviderStatePersistenceFailure(paymentId, failure);
    }
    return attached && recovery.stripeEventId() != null
        ? new RecoveredProviderIntent(
            recovery.stripeEventId(),
            recovery.intentId(),
            intent.getStatus(),
            intent.getCancellationReason())
        : null;
  }

  private record IntentRecovery(
      PaymentWorkflowState payment,
      String intentId,
      PaymentStatusChange change,
      String stripeEventId) {
    private IntentRecovery(
        PaymentWorkflowState payment, String intentId, PaymentStatusChange change) {
      this(payment, intentId, change, null);
    }
  }
}
