package com.theok.kra.shell.payment.persistence.delivery;

import com.theok.kra.core.payment.domain.PaymentStatus;
import java.util.Arrays;

/** Payment integration-event contract shared by the outbox and its durable consumer receipt. */
public enum PaymentEventType {
  REQUEST_ACCEPTED("PaymentRequestAccepted", true),
  RETRY_REQUESTED("PaymentRetryRequested", true),
  CANCELLATION_REQUESTED("PaymentCancellationRequested", true),
  WEBHOOK_RECEIVED("PaymentWebhookReceived", true),
  SUCCEEDED("PaymentSucceeded", false),
  CANCELLED("PaymentCancelled", false);

  private final String eventName;
  private final boolean wakesSaga;

  PaymentEventType(String eventName, boolean wakesSaga) {
    this.eventName = eventName;
    this.wakesSaga = wakesSaga;
  }

  public String eventName() {
    return eventName;
  }

  public boolean wakesSaga() {
    return wakesSaga;
  }

  public static PaymentEventType fromEventName(String eventName) {
    return Arrays.stream(values())
        .filter(type -> type.eventName.equals(eventName))
        .findFirst()
        .orElseThrow(() -> new IllegalArgumentException("Unknown payment event type " + eventName));
  }

  public static PaymentEventType forTerminalStatus(PaymentStatus status) {
    return switch (status) {
      case SUCCEEDED -> SUCCEEDED;
      case CANCELLED -> CANCELLED;
      default -> null;
    };
  }
}
