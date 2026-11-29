package com.theok.kra.shell.payment.persistence.coordination;

import static java.util.Objects.requireNonNull;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.theok.kra.core.payment.domain.PaymentStatusChange;
import com.theok.kra.core.payment.domain.TerminalReason;
import com.theok.kra.shell.payment.crypto.EncryptedClientSecret;
import com.theok.kra.shell.payment.persistence.delivery.PaymentEventType;
import com.theok.kra.shell.payment.persistence.delivery.PaymentOutboxAppender;
import com.theok.kra.shell.payment.persistence.delivery.PaymentStripeEventApplicationPersister;
import com.theok.kra.shell.payment.persistence.delivery.PaymentStripeEventAssociationLoader;
import com.theok.kra.shell.payment.persistence.delivery.PaymentStripeWebhookHandoffPersister;
import com.theok.kra.shell.payment.persistence.delivery.UnappliedStripePaymentIntent;
import com.theok.kra.shell.payment.persistence.lifecycle.PaymentCancellationPersister;
import com.theok.kra.shell.payment.persistence.lifecycle.PaymentIntentCreationPersister;
import com.theok.kra.shell.payment.persistence.lifecycle.PaymentReconciliationPersister;
import com.theok.kra.shell.payment.persistence.lifecycle.PaymentStatusTransitionPersister;
import com.theok.kra.shell.payment.persistence.request.PaymentRequestRegistrationPersister;
import com.theok.kra.shell.payment.persistence.request.PaymentRequestStatePersister;
import java.util.UUID;
import org.jooq.DSLContext;

/** Transaction-bound workflow operations composed from focused persistence collaborators. */
public final class PaymentWorkflowPersistence {
  private final DSLContext dsl;
  private final ObjectMapper objectMapper;
  private final PaymentWorkflowLoader loader;
  private final PaymentIntentCreationPersister intentCreation;
  private final PaymentReconciliationPersister reconciliation;
  private final PaymentStatusTransitionPersister statusTransitions;
  private final PaymentCancellationPersister cancellation;
  private final PaymentStripeEventAssociationLoader stripeEvents;
  private final PaymentStripeEventApplicationPersister stripeEventApplication;
  private final PaymentStripeWebhookHandoffPersister handoffs;
  private final PaymentRequestRegistrationPersister registration;
  private final PaymentRequestStatePersister requestStates;

  PaymentWorkflowPersistence(DSLContext dsl, ObjectMapper objectMapper) {
    this.dsl = dsl;
    this.objectMapper = objectMapper;
    loader = new PaymentWorkflowLoader(dsl);
    intentCreation = new PaymentIntentCreationPersister(dsl);
    reconciliation = new PaymentReconciliationPersister(dsl);
    statusTransitions = new PaymentStatusTransitionPersister(dsl, loader);
    cancellation = new PaymentCancellationPersister(dsl, loader);
    stripeEvents = new PaymentStripeEventAssociationLoader(dsl);
    stripeEventApplication = new PaymentStripeEventApplicationPersister(dsl);
    handoffs = new PaymentStripeWebhookHandoffPersister(dsl, objectMapper);
    registration = new PaymentRequestRegistrationPersister(dsl);
    requestStates = new PaymentRequestStatePersister(dsl);
  }

  public PaymentWorkflowState load(UUID paymentId) {
    return loader.load(paymentId);
  }

  public PaymentWorkflowState loadByRequestId(UUID requestId) {
    return loader.loadByRequestId(requestId);
  }

  public PaymentWorkflowState loadByRequestIdAfterLockingRequest(UUID requestId) {
    requestStates.lockRequestById(requestId);
    return loader.loadByRequestId(requestId);
  }

  public UUID registerPayment(UUID requestId) {
    return registration.register(requestId);
  }

  public PaymentWorkflowState loadForIntentCreationForUpdate(UUID paymentId) {
    return intentCreation.loadForIntentCreationForUpdate(paymentId);
  }

  public boolean markCreationUncertain(UUID paymentId, String reason) {
    var marked = reconciliation.markCreationUncertain(paymentId, reason);
    if (marked) reenqueueUnappliedStripeEvents(paymentId);
    return marked;
  }

  public boolean claimIntentCreation(
      UUID paymentId, UUID operationId, String key, String fingerprint) {
    return intentCreation.claim(paymentId, operationId, key, fingerprint);
  }

  public boolean persistCreatedIntent(
      UUID paymentId,
      UUID operationId,
      String intentId,
      EncryptedClientSecret envelope,
      PaymentStatusChange change) {
    var persisted =
        intentCreation.persistCreatedIntent(paymentId, operationId, intentId, envelope, change);
    if (persisted) reenqueueUnappliedStripeEvents(paymentId);
    return persisted;
  }

  public boolean recoverCreatedIntent(
      UUID paymentId, String intentId, EncryptedClientSecret envelope, PaymentStatusChange change) {
    return intentCreation.recoverCreatedIntent(paymentId, intentId, envelope, change);
  }

  public PaymentStatusTransition applyPaymentStatusChange(
      UUID paymentId, PaymentStatusChange change, TerminalReason reason) {
    var result = statusTransitions.update(paymentId, change, reason);
    appendTerminalOutbox(paymentId, change, result);
    return result;
  }

  public PaymentStatusTransition finalizeWithoutProviderIntent(
      UUID paymentId, PaymentStatusChange change, TerminalReason origin) {
    var result = statusTransitions.finalizeWithoutProviderIntent(paymentId, change, origin);
    appendTerminalOutbox(paymentId, change, result);
    return result;
  }

  public PaymentCancellationDecision cancellationDecision(UUID paymentId) {
    requestStates.recordCheckoutExpiry(paymentId);
    return cancellation.decisionFor(paymentId);
  }

  public PaymentCancellationOriginClaim claimCancellationOrigin(
      UUID paymentId, String expectedIntentId, TerminalReason origin) {
    return cancellation.claimOrigin(paymentId, expectedIntentId, origin);
  }

  public boolean resolveUndeterminedCancellation(UUID paymentId, TerminalReason reason) {
    return cancellation.resolveUndetermined(paymentId, reason);
  }

  public boolean markOperationalFailureIfUndeterminedCancellation(UUID paymentId, String reason) {
    return cancellation.markOperationalFailureIfUndeterminedCancellation(paymentId, reason);
  }

  public String findWebhookStripeEventId(UUID paymentId, UUID eventId, String intentId) {
    return stripeEvents.findWebhookStripeEventId(paymentId, eventId, intentId);
  }

  public String findWebhookStripePaymentIntentId(UUID paymentId, UUID eventId) {
    return stripeEvents.findWebhookStripePaymentIntentId(paymentId, eventId);
  }

  public UnappliedStripePaymentIntent loadUnappliedStripePaymentIntent(
      UUID paymentId, String intentId) {
    return stripeEvents.loadUnappliedStripePaymentIntent(paymentId, intentId);
  }

  public UnappliedStripePaymentIntent loadUnappliedStripePaymentIntent(UUID paymentId) {
    return stripeEvents.loadUnappliedStripePaymentIntent(paymentId);
  }

  public void markWebhookStripeEventApplied(
      String eventId,
      UUID paymentId,
      String intentId,
      String stripeStatus,
      String cancellationReason) {
    stripeEventApplication.markApplied(
        eventId, paymentId, intentId, stripeStatus, cancellationReason);
  }

  public void markCancellationResolved(UUID paymentId) {
    cancellation.markResolved(paymentId);
  }

  public void markReconciliationRequired(UUID paymentId, String reason) {
    if (!markCreationUncertain(paymentId, reason)) reconciliation.markRequired(paymentId, reason);
  }

  public boolean clearVerifiedAwaitingCustomerReconciliation(UUID paymentId) {
    return reconciliation.clearVerifiedAwaitingCustomerReconciliation(paymentId);
  }

  public boolean markOperationalFailure(UUID paymentId, String reason) {
    return requestStates.markOperationalFailure(
        requestStates.lockRequestByPaymentId(paymentId), reason);
  }

  public boolean markRequestOnlyOperationalFailure(UUID requestId, String reason) {
    return requestStates.markRequestOnlyOperationalFailure(requestId, reason);
  }

  private void reenqueueUnappliedStripeEvents(UUID paymentId) {
    var payment =
        requireNonNull(loader.load(paymentId), "Payment " + paymentId + " does not exist");
    for (var eventId : stripeEvents.loadUnappliedStripeEventIds(paymentId)) {
      handoffs.append(payment.paymentRequestId(), paymentId, eventId);
    }
  }

  private void appendTerminalOutbox(
      UUID paymentId, PaymentStatusChange change, PaymentStatusTransition result) {
    if (!(result instanceof PaymentStatusTransition.Updated)) return;
    var type = PaymentEventType.forTerminalStatus(change.nextStatus());
    if (type != null) {
      var payment =
          requireNonNull(loader.load(paymentId), "Payment " + paymentId + " does not exist");
      PaymentOutboxAppender.append(dsl, payment.paymentRequestId(), paymentId, type, objectMapper);
    }
  }
}
