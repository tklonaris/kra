package com.theok.kra.shell.payment.persistence.delivery;

public enum PaymentConsumerEventStatus {
  PENDING,
  ACCEPTED,
  SKIPPED,
  DLQ_REQUESTED
}
