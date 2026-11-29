package com.theok.kra.core.payment.domain;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.theok.kra.core.payment.dto.PaymentRequestSetup;
import java.time.Instant;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class PaymentTest {
  @Test
  void onlyAudPositivePaymentIsValid() {
    assertThrows(IllegalArgumentException.class, () -> new PaymentSpec(null, 100, "AUD"));
    assertThrows(
        IllegalArgumentException.class, () -> new PaymentSpec(UUID.randomUUID(), 0, "AUD"));
    assertThrows(
        IllegalArgumentException.class, () -> new PaymentSpec(UUID.randomUUID(), 100, "USD"));
  }

  @Test
  void statusValuesRequireNonNullInputs() {
    assertThrows(NullPointerException.class, () -> new PaymentStatusDecision.Change(null));
    assertThrows(
        NullPointerException.class,
        () -> new ExpectedPaymentStatusChange(null, PaymentStatus.SUCCEEDED));
  }

  @Test
  void setupStringDoesNotExposeClientSecret() {
    var setup = new PaymentRequestSetup(PaymentRequestSetupStatus.AVAILABLE, "secret-value");
    assertFalse(setup.toString().contains("secret-value"));
  }

  @Test
  void terminalStatusIsRecognised() {
    assertTrue(PaymentStatus.SUCCEEDED.terminal());
    assertTrue(PaymentStatus.CANCELLED.terminal());
    assertFalse(PaymentStatus.PROCESSING.terminal());
  }

  @Test
  void checkoutExpiryAppliesOnlyBeforeProcessing() {
    assertTrue(PaymentStatus.REQUESTED.checkoutExpiryApplies());
    assertTrue(PaymentStatus.AWAITING_CUSTOMER.checkoutExpiryApplies());
    assertFalse(PaymentStatus.PROCESSING.checkoutExpiryApplies());
    assertFalse(PaymentStatus.SUCCEEDED.checkoutExpiryApplies());
  }

  @Test
  void paymentRequestStatusOnlyPermitsLifecycleTransitions() {
    assertTrue(PaymentRequestStatus.ACCEPTED.canTransitionTo(PaymentRequestStatus.CANCELLED));
    assertTrue(
        PaymentRequestStatus.RECONCILING_PROVIDER_STATE.canTransitionTo(
            PaymentRequestStatus.WAITING_FOR_CUSTOMER));
    assertFalse(
        PaymentRequestStatus.CREATING_PROVIDER_INTENT.canTransitionTo(
            PaymentRequestStatus.ACCEPTED));
    assertFalse(
        PaymentRequestStatus.WAITING_FOR_PROCESSING_OUTCOME.canTransitionTo(
            PaymentRequestStatus.WAITING_FOR_CUSTOMER));
  }

  @Test
  void providerFactsMayAdvanceRequestedPaymentToProcessing() {
    assertStatusChange(
        PaymentStatus.REQUESTED,
        PaymentStatus.PROCESSING,
        assertInstanceOf(
                PaymentStatusDecision.Change.class,
                PaymentStatusTransitions.providerStatus(
                    PaymentStatus.REQUESTED, PaymentStatusUpdate.PROCESSING))
            .statusChange());
  }

  @Test
  void statusUpdatesCannotRegressTerminalPayment() {
    assertEquals(
        new PaymentStatusDecision.NoChange(),
        PaymentStatusTransitions.providerStatus(
            PaymentStatus.SUCCEEDED, PaymentStatusUpdate.PROCESSING));
    assertEquals(
        new PaymentStatusDecision.NoChange(),
        PaymentStatusTransitions.providerStatus(
            PaymentStatus.SUCCEEDED, PaymentStatusUpdate.AWAITING_CUSTOMER));
  }

  @Test
  void paymentSetupStatusIsPureLifecycleRule() {
    var now = Instant.parse("2026-01-01T00:00:00Z");
    assertEquals(
        PaymentRequestSetupStatus.PENDING,
        PaymentRequestSetupStatuses.resolve(PaymentStatus.REQUESTED, now.plusSeconds(1), now));
    assertEquals(
        PaymentRequestSetupStatus.AVAILABLE,
        PaymentRequestSetupStatuses.resolve(
            PaymentStatus.AWAITING_CUSTOMER, now.plusSeconds(1), now));
    assertEquals(
        PaymentRequestSetupStatus.EXPIRED,
        PaymentRequestSetupStatuses.resolve(PaymentStatus.AWAITING_CUSTOMER, now, now));
    assertEquals(
        PaymentRequestSetupStatus.UNAVAILABLE,
        PaymentRequestSetupStatuses.resolve(PaymentStatus.SUCCEEDED, now.plusSeconds(1), now));
    assertEquals(
        PaymentRequestSetupStatus.UNAVAILABLE,
        PaymentRequestSetupStatuses.resolve(PaymentStatus.CANCELLED, now.plusSeconds(1), now));
  }

  @Test
  void availableSetupRequiresClientSecret() {
    assertThrows(
        IllegalArgumentException.class,
        () -> new PaymentRequestSetup(PaymentRequestSetupStatus.AVAILABLE));
    assertThrows(
        IllegalArgumentException.class,
        () -> new PaymentRequestSetup(PaymentRequestSetupStatus.PENDING, "secret"));
    assertEquals(
        "secret",
        new PaymentRequestSetup(PaymentRequestSetupStatus.AVAILABLE, "secret").clientSecret());
  }

  @Test
  void paymentStatusCentralisesProviderTransitionOutcomes() {
    assertChange(PaymentStatus.REQUESTED, PaymentStatusUpdate.AWAITING_CUSTOMER);
    assertChange(PaymentStatus.REQUESTED, PaymentStatusUpdate.PROCESSING);
    assertChange(PaymentStatus.AWAITING_CUSTOMER, PaymentStatusUpdate.SUCCEEDED);
    assertChange(PaymentStatus.PROCESSING, PaymentStatusUpdate.CANCELLED);
    assertEquals(
        new PaymentStatusDecision.NoChange(),
        PaymentStatusTransitions.providerStatus(
            PaymentStatus.PROCESSING, PaymentStatusUpdate.AWAITING_CUSTOMER));
    assertEquals(
        new PaymentStatusDecision.NoChange(),
        PaymentStatusTransitions.providerStatus(
            PaymentStatus.SUCCEEDED, PaymentStatusUpdate.SUCCEEDED));
    assertEquals(
        new PaymentStatusDecision.ConflictingTerminalOutcome(
            PaymentStatus.SUCCEEDED, PaymentStatus.CANCELLED),
        PaymentStatusTransitions.providerStatus(
            PaymentStatus.SUCCEEDED, PaymentStatusUpdate.CANCELLED));
  }

  @Test
  void lifecycleStateOwnsIntentCreationAndLocalCancellation() {
    assertStatusChange(
        PaymentStatus.REQUESTED,
        PaymentStatus.AWAITING_CUSTOMER,
        PaymentStatusTransitions.intentCreated(PaymentStatus.REQUESTED));
    assertThrows(
        IllegalStateException.class,
        () -> PaymentStatusTransitions.intentCreated(PaymentStatus.PROCESSING));
    assertStatusChange(
        PaymentStatus.REQUESTED,
        PaymentStatus.CANCELLED,
        new PaymentLifecycleState(
                PaymentStatus.REQUESTED,
                IntentCreationState.NOT_STARTED,
                false,
                true,
                TerminalReason.CUSTOMER_CANCELLED)
            .cancelWithoutProviderIntent());
    assertThrows(
        IllegalStateException.class,
        () ->
            new PaymentLifecycleState(
                    PaymentStatus.PROCESSING, IntentCreationState.KNOWN, true, false, null)
                .cancelWithoutProviderIntent());
    assertThrows(
        IllegalStateException.class,
        () ->
            new PaymentLifecycleState(
                    PaymentStatus.REQUESTED, IntentCreationState.ATTEMPTING, false, false, null)
                .cancelWithoutProviderIntent());
  }

  @Test
  void lifecycleStateOwnsProviderIntentEligibility() {
    var eligible =
        new PaymentLifecycleState(
            PaymentStatus.REQUESTED, IntentCreationState.NOT_STARTED, false, false, null);
    assertTrue(eligible.permitsProviderIntentCreation(false));
    assertFalse(eligible.permitsProviderIntentCreation(true));
    assertFalse(
        new PaymentLifecycleState(
                PaymentStatus.AWAITING_CUSTOMER,
                IntentCreationState.NOT_STARTED,
                false,
                false,
                null)
            .permitsProviderIntentCreation(false));
    assertFalse(
        new PaymentLifecycleState(
                PaymentStatus.REQUESTED, IntentCreationState.NOT_STARTED, true, false, null)
            .permitsProviderIntentCreation(false));
    assertFalse(
        new PaymentLifecycleState(
                PaymentStatus.REQUESTED, IntentCreationState.NOT_STARTED, false, true, null)
            .permitsProviderIntentCreation(false));
  }

  @Test
  void cancellationResolvesOnlyDeterminateOutcomesAfterLocalClaim() {
    var state =
        new PaymentLifecycleState(
            PaymentStatus.AWAITING_CUSTOMER,
            IntentCreationState.KNOWN,
            true,
            true,
            TerminalReason.CUSTOMER_CANCELLED);
    assertTrue(
        state.cancellationIsResolvedBy(PaymentStatus.CANCELLED, TerminalReason.CUSTOMER_CANCELLED));
    assertTrue(state.cancellationIsResolvedBy(PaymentStatus.SUCCEEDED, null));
    assertFalse(
        state.cancellationIsResolvedBy(PaymentStatus.CANCELLED, TerminalReason.CAUSE_UNDETERMINED));
    assertFalse(
        new PaymentLifecycleState(
                PaymentStatus.AWAITING_CUSTOMER, IntentCreationState.KNOWN, true, true, null)
            .cancellationIsResolvedBy(PaymentStatus.CANCELLED, TerminalReason.PROVIDER_CANCELLED));
  }

  @Test
  void cancellationReasonPolicyStaysWithReason() {
    assertTrue(TerminalReason.CUSTOMER_CANCELLED.isLocalCancellation());
    assertTrue(TerminalReason.CHECKOUT_EXPIRED.isLocalCancellation());
    assertFalse(TerminalReason.PROVIDER_CANCELLED.isLocalCancellation());
    assertTrue(TerminalReason.PROVIDER_CANCELLED.resolvesUndeterminedCancellation());
    assertFalse(TerminalReason.CAUSE_UNDETERMINED.resolvesUndeterminedCancellation());
  }

  private void assertChange(PaymentStatus current, PaymentStatusUpdate update) {
    assertStatusChange(
        current,
        PaymentStatus.valueOf(update.name()),
        assertInstanceOf(
                PaymentStatusDecision.Change.class,
                PaymentStatusTransitions.providerStatus(current, update))
            .statusChange());
  }

  private void assertStatusChange(
      PaymentStatus expected, PaymentStatus next, PaymentStatusChange actual) {
    assertEquals(expected, actual.expectedStatus());
    assertEquals(next, actual.nextStatus());
  }
}
