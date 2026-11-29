package com.theok.kra.shell.payment.configuration;

import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

@ConfigurationProperties("payments.temporal")
public record PaymentTemporalProperties(
    String taskQueue,
    @DefaultValue("PT30M") Duration checkoutWindow,
    @DefaultValue("PT60M") Duration processingWindow,
    @DefaultValue("PT2M") Duration reconciliationInterval,
    @DefaultValue("PT2M") Duration activityStartToCloseTimeout,
    @DefaultValue("PT10M") Duration activityScheduleToCloseTimeout,
    @DefaultValue("3") int activityMaximumAttempts) {
  public PaymentTemporalProperties {
    if (taskQueue == null || taskQueue.isBlank()) {
      throw new IllegalArgumentException("Payment Temporal task queue must not be blank");
    }
    requirePositive(checkoutWindow, "Checkout window");
    requirePositive(processingWindow, "Processing window");
    requirePositive(reconciliationInterval, "Reconciliation interval");
    requirePositive(activityStartToCloseTimeout, "Activity start-to-close timeout");
    if (activityScheduleToCloseTimeout.compareTo(activityStartToCloseTimeout) < 0) {
      throw new IllegalArgumentException(
          "Activity schedule-to-close timeout must not be shorter than one attempt");
    }
    if (activityMaximumAttempts <= 0) {
      throw new IllegalArgumentException("Activity maximum attempts must be positive");
    }
  }

  private static void requirePositive(Duration value, String label) {
    if (value == null || value.isZero() || value.isNegative()) {
      throw new IllegalArgumentException(label + " must be positive");
    }
  }
}
