package com.theok.kra.shell.payment.workflow.operations;

import static com.theok.kra.shell.payment.workflow.operations.StripePaymentIntentVerification.requireCreatedIntentId;
import static java.util.Objects.requireNonNull;

import com.stripe.exception.StripeException;
import com.stripe.model.PaymentIntent;
import com.stripe.net.RequestOptions;
import com.stripe.param.PaymentIntentCreateParams;
import com.theok.kra.core.payment.domain.IntentCreationState;
import com.theok.kra.core.payment.domain.PaymentStatusChange;
import com.theok.kra.core.payment.domain.PaymentStatusTransitions;
import com.theok.kra.shell.payment.crypto.ClientSecretCipher;
import com.theok.kra.shell.payment.persistence.coordination.PaymentWorkflowPersister;
import com.theok.kra.shell.payment.persistence.coordination.PaymentWorkflowState;
import com.theok.kra.shell.payment.workflow.stripe.StripePaymentGateway;
import com.theok.kra.shell.payment.workflow.temporal.PaymentWorkflowControlState;
import java.time.Duration;
import java.util.Locale;
import java.util.UUID;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Component;

/** Creates a Stripe intent only after recording its durable creation claim. */
@Component
@Profile("payments")
public class PaymentIntentCreationOperations {
  private static final Duration STRIPE_IDEMPOTENCY_WINDOW = Duration.ofHours(23);
  private final PaymentWorkflowPersister workflow;
  private final StripePaymentGateway stripe;
  private final ClientSecretCipher cipher;
  private final PaymentLifecycleReconciliationOperations lifecycle;
  private final PaymentUncertainIntentRecoveryOperations recovery;

  public PaymentIntentCreationOperations(
      PaymentWorkflowPersister workflow,
      StripePaymentGateway stripe,
      ClientSecretCipher cipher,
      PaymentLifecycleReconciliationOperations lifecycle,
      PaymentUncertainIntentRecoveryOperations recovery) {
    this.workflow = workflow;
    this.stripe = stripe;
    this.cipher = cipher;
    this.lifecycle = lifecycle;
    this.recovery = recovery;
  }

  public PaymentWorkflowControlState initialise(UUID paymentId) throws StripeException {
    var payment = loadRequired(paymentId);
    if (payment.reconciliationRequired()) return reconcileIntentCreation(payment);
    if (payment.status().terminal() || payment.checkoutExpired())
      return PaymentWorkflowControlState.from(payment);
    if (payment.cancellationRequested()) return lifecycle.reconcileCancellation(paymentId);
    if (payment.intentId() == null) {
      var operation = claimCreation(paymentId);
      if (operation != null) createStripeIntent(paymentId, operation);
    }
    var current = loadRequired(paymentId);
    return current.cancellationRequested() || current.checkoutExpired()
        ? lifecycle.reconcileCancellation(paymentId)
        : PaymentWorkflowControlState.from(current);
  }

  public PaymentWorkflowControlState reconcileIntentCreation(UUID paymentId)
      throws StripeException {
    return reconcileIntentCreation(loadRequired(paymentId));
  }

  private PaymentWorkflowControlState reconcileIntentCreation(PaymentWorkflowState payment)
      throws StripeException {
    var id = payment.paymentId();
    if (payment.mayRecoverUncertainProviderIntent()) return reconcileUncertainFromWebhook(id);
    if (payment.requiresTerminalCancellationCauseReconciliation()
        || payment.cancellationRequested()) {
      return lifecycle.reconcileCancellation(id);
    }
    if (!payment.reconciliationRequired()) return PaymentWorkflowControlState.from(payment);
    return refreshIntentStatus(id);
  }

  private PaymentWorkflowControlState reconcileUncertainFromWebhook(UUID paymentId)
      throws StripeException {
    var recovered = recovery.recoverFromDurableWebhook(paymentId);
    var refreshed =
        refreshIntentStatus(paymentId, recovered == null ? null : recovered.stripeEventId());
    var state = refreshed.complete() ? refreshed : lifecycle.reconcileCancellation(paymentId);
    if (recovered != null && !state.reconciliationRequired()) {
      workflow.transaction(
          tx -> {
            tx.markWebhookStripeEventApplied(
                recovered.stripeEventId(),
                paymentId,
                recovered.intentId(),
                recovered.providerStatus(),
                recovered.providerCancellationReason());
            return null;
          });
    }
    return state;
  }

  private PaymentWorkflowControlState refreshIntentStatus(UUID paymentId, String recoveredEventId)
      throws StripeException {
    String eventId =
        recoveredEventId == null
            ? workflow.transaction(
                tx -> {
                  var payment = tx.load(paymentId);
                  if (payment == null || payment.intentId() == null) return null;
                  var event = tx.loadUnappliedStripePaymentIntent(paymentId, payment.intentId());
                  return event == null ? null : event.stripeEventId();
                })
            : recoveredEventId;
    return lifecycle.refreshIntentStatus(paymentId, eventId);
  }

  private PaymentWorkflowControlState refreshIntentStatus(UUID paymentId) throws StripeException {
    return refreshIntentStatus(paymentId, null);
  }

  private CreationOperation claimCreation(UUID paymentId) {
    var result =
        workflow.transaction(
            tx -> {
              var payment =
                  requireNonNull(
                      tx.loadForIntentCreationForUpdate(paymentId),
                      "Payment " + paymentId + " does not exist");
              if (!payment
                  .lifecycleState()
                  .permitsProviderIntentCreation(payment.checkoutExpired()))
                return new NoLongerEligible();
              if (requiresCreationReconciliation(payment)) {
                tx.markCreationUncertain(
                    paymentId, "Stripe creation outcome requires reconciliation");
                return new ReconciliationRequired();
              }
              var fingerprint =
                  payment.amountMinor() + ":" + payment.currency() + ":automatic-card";
              var operationId =
                  payment.creationOperationId() == null
                      ? UUID.randomUUID()
                      : payment.creationOperationId();
              var key =
                  payment.stripeIdempotencyKey() == null
                      ? "kra-payment-" + paymentId + "-" + operationId
                      : payment.stripeIdempotencyKey();
              if (payment.creationRequestFingerprint() != null
                  && !payment.creationRequestFingerprint().equals(fingerprint)) {
                throw new IllegalStateException("Stripe creation parameters changed");
              }
              return tx.claimIntentCreation(paymentId, operationId, key, fingerprint)
                  ? new CreationOperation(
                      operationId,
                      payment.amountMinor(),
                      payment.currency(),
                      key,
                      PaymentStatusTransitions.intentCreated(payment.status()))
                  : new NoLongerEligible();
            });
    return switch (result) {
      case NoLongerEligible ignored -> null;
      case ReconciliationRequired ignored ->
          throw new PaymentCreationRequiresReconciliation(paymentId);
      case CreationOperation operation -> operation;
    };
  }

  private void createStripeIntent(UUID paymentId, CreationOperation operation)
      throws StripeException {
    PaymentIntent intent;
    try {
      intent =
          stripe.create(
              PaymentIntentCreateParams.builder()
                  .setAmount(operation.amount())
                  .setCurrency(operation.currency().toLowerCase(Locale.ROOT))
                  .setCaptureMethod(PaymentIntentCreateParams.CaptureMethod.AUTOMATIC)
                  .addAllowedPaymentMethodType(
                      PaymentIntentCreateParams.AllowedPaymentMethodType.CARD)
                  .putMetadata("kra_payment_id", paymentId.toString())
                  .build(),
              RequestOptions.builder().setIdempotencyKey(operation.key()).build());
    } catch (StripeException failure) {
      workflow.transaction(
          tx ->
              tx.markCreationUncertain(
                  paymentId, "Stripe create failed before its outcome was known"));
      throw new PaymentCreationRequiresReconciliation(paymentId, failure);
    }
    persistCreatedIntentAfterStripeCreate(paymentId, intent, operation);
  }

  private void persistCreatedIntentAfterStripeCreate(
      UUID paymentId, PaymentIntent intent, CreationOperation operation) {
    final boolean persisted;
    try {
      var current = loadRequired(paymentId);
      var intentId = requireCreatedIntentId(intent, current);
      var envelope = cipher.encrypt(paymentId.toString(), requireNonNull(intent.getClientSecret()));
      persisted =
          workflow.transaction(
              tx ->
                  tx.persistCreatedIntent(
                      paymentId, operation.operationId(), intentId, envelope, operation.change()));
    } catch (Exception failure) {
      try {
        workflow.transaction(
            tx ->
                tx.markCreationUncertain(
                    paymentId, "Stripe create succeeded but local intent persistence failed"));
      } catch (Exception reconciliationFailure) {
        failure.addSuppressed(reconciliationFailure);
      }
      throw new PaymentCreationRequiresReconciliation(paymentId, failure);
    }
    if (!persisted) {
      var current = loadRequired(paymentId);
      if (current.intentId() == null) {
        workflow.transaction(
            tx ->
                tx.markCreationUncertain(
                    paymentId, "Stripe create succeeded but its intent ID could not be persisted"));
      } else if (!current.intentId().equals(intent.getId())) {
        throw new IllegalStateException(
            "Payment %s is associated with %s, not created intent %s"
                .formatted(paymentId, current.intentId(), intent.getId()));
      }
    }
  }

  private PaymentWorkflowState loadRequired(UUID paymentId) {
    return requireNonNull(
        workflow.transaction(tx -> tx.load(paymentId)), "Payment " + paymentId + " does not exist");
  }

  private boolean requiresCreationReconciliation(PaymentWorkflowState payment) {
    return payment.intentCreationState() == IntentCreationState.UNCERTAIN
        || (payment.intentCreationState() == IntentCreationState.ATTEMPTING
            && payment.creationAttemptedAt() != null
            && payment
                .creationAttemptedAt()
                .toInstant()
                .isBefore(payment.databaseNow().minus(STRIPE_IDEMPOTENCY_WINDOW)));
  }

  private record CreationOperation(
      UUID operationId, long amount, String currency, String key, PaymentStatusChange change)
      implements CreationClaimResult {}

  private sealed interface CreationClaimResult
      permits NoLongerEligible, ReconciliationRequired, CreationOperation {}

  private record NoLongerEligible() implements CreationClaimResult {}

  private record ReconciliationRequired() implements CreationClaimResult {}
}
