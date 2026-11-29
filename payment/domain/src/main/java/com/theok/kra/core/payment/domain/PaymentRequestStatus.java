package com.theok.kra.core.payment.domain;

import java.util.EnumSet;
import java.util.Set;

public enum PaymentRequestStatus {
  ACCEPTED,
  CANCELLED,
  CREATING_PROVIDER_INTENT,
  WAITING_FOR_CUSTOMER,
  WAITING_FOR_PROCESSING_OUTCOME,
  RECONCILING_CANCELLATION,
  RECONCILING_PROVIDER_STATE,
  COMPLETED,
  FAILED;

  public boolean canTransitionTo(PaymentRequestStatus next) {
    return allowedTransitions().contains(next);
  }

  public void requireTransitionTo(PaymentRequestStatus next) {
    if (!canTransitionTo(next)) {
      throw new IllegalStateException(
          "Payment request status %s cannot transition to %s".formatted(this, next));
    }
  }

  public boolean allowsProviderIntentRecovery() {
    return this == CREATING_PROVIDER_INTENT
        || this == RECONCILING_CANCELLATION
        || this == RECONCILING_PROVIDER_STATE;
  }

  public boolean allowsPaymentRegistration() {
    return this == ACCEPTED || this == FAILED;
  }

  public boolean allowsOperationalRetry() {
    return this == FAILED;
  }

  public boolean acceptsCancellationRequest() {
    return this != CANCELLED && this != COMPLETED;
  }

  public boolean preventsCheckoutSetup() {
    return switch (this) {
      case CANCELLED, RECONCILING_CANCELLATION, RECONCILING_PROVIDER_STATE, COMPLETED, FAILED ->
          true;
      default -> false;
    };
  }

  public PaymentRequestStatus nextForPaymentStatus(
      PaymentStatus paymentStatus, boolean reconciliationRequired) {
    return switch (paymentStatus) {
      case REQUESTED -> this;
      case AWAITING_CUSTOMER -> WAITING_FOR_CUSTOMER;
      case PROCESSING -> WAITING_FOR_PROCESSING_OUTCOME;
      case SUCCEEDED -> COMPLETED;
      case CANCELLED -> reconciliationRequired ? RECONCILING_PROVIDER_STATE : COMPLETED;
    };
  }

  public PaymentRequestStatus reenterForPayment(
      PaymentStatus paymentStatus, boolean reconciliationRequired, boolean cancellationRequested) {
    if (paymentStatus.terminal()) {
      return nextForPaymentStatus(paymentStatus, reconciliationRequired);
    }
    if (cancellationRequested) {
      return RECONCILING_CANCELLATION;
    }
    if (paymentStatus == PaymentStatus.REQUESTED && reconciliationRequired) {
      return RECONCILING_PROVIDER_STATE;
    }
    if (paymentStatus == PaymentStatus.REQUESTED) {
      return CREATING_PROVIDER_INTENT;
    }
    return nextForPaymentStatus(paymentStatus, reconciliationRequired);
  }

  private Set<PaymentRequestStatus> allowedTransitions() {
    return switch (this) {
      case ACCEPTED -> EnumSet.of(ACCEPTED, CANCELLED, CREATING_PROVIDER_INTENT, FAILED);
      case CANCELLED -> EnumSet.of(CANCELLED);
      case CREATING_PROVIDER_INTENT ->
          EnumSet.of(
              CREATING_PROVIDER_INTENT,
              WAITING_FOR_CUSTOMER,
              RECONCILING_CANCELLATION,
              RECONCILING_PROVIDER_STATE,
              COMPLETED,
              FAILED);
      case WAITING_FOR_CUSTOMER ->
          EnumSet.of(
              WAITING_FOR_CUSTOMER,
              WAITING_FOR_PROCESSING_OUTCOME,
              RECONCILING_CANCELLATION,
              RECONCILING_PROVIDER_STATE,
              COMPLETED,
              FAILED);
      case WAITING_FOR_PROCESSING_OUTCOME ->
          EnumSet.of(
              WAITING_FOR_PROCESSING_OUTCOME,
              RECONCILING_CANCELLATION,
              RECONCILING_PROVIDER_STATE,
              COMPLETED,
              FAILED);
      case RECONCILING_CANCELLATION ->
          EnumSet.of(RECONCILING_CANCELLATION, RECONCILING_PROVIDER_STATE, COMPLETED, FAILED);
      case RECONCILING_PROVIDER_STATE ->
          EnumSet.of(
              RECONCILING_PROVIDER_STATE,
              WAITING_FOR_CUSTOMER,
              RECONCILING_CANCELLATION,
              COMPLETED,
              FAILED);
      case COMPLETED ->
          EnumSet.of(COMPLETED, FAILED, RECONCILING_CANCELLATION, RECONCILING_PROVIDER_STATE);
      case FAILED ->
          EnumSet.of(
              FAILED,
              CANCELLED,
              CREATING_PROVIDER_INTENT,
              WAITING_FOR_CUSTOMER,
              WAITING_FOR_PROCESSING_OUTCOME,
              RECONCILING_CANCELLATION,
              RECONCILING_PROVIDER_STATE,
              COMPLETED);
    };
  }
}
