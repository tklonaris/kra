package com.theok.kra.shell.payment.persistence.request;

/** Immutable audit facts for the request-owned saga lifecycle. */
public enum PaymentRequestLifecycleEventType {
  ACCEPTED,
  REGISTERED,
  INTENT_CREATED,
  INTENT_CREATION_UNCERTAIN,
  PAYMENT_STATUS_CHANGED,
  CANCELLATION_REQUESTED,
  CANCELLATION_CAUSE_RESOLVED,
  CANCELLED,
  CHECKOUT_EXPIRED,
  RECONCILIATION_REQUIRED,
  RECONCILIATION_RESOLVED,
  OPERATIONAL_FAILURE,
  RETRY_REQUESTED,
  REENTERED
}
