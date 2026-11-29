package com.theok.kra.shell.payment.configuration;

import static org.junit.jupiter.api.Assertions.assertThrows;

import java.time.Duration;
import org.junit.jupiter.api.Test;

class PaymentTemporalPropertiesTest {
  @Test
  void requiresTaskQueueAndPositiveWindows() {
    assertThrows(
        IllegalArgumentException.class,
        () -> properties(" ", Duration.ofHours(1), Duration.ofMinutes(2)));
    assertThrows(
        IllegalArgumentException.class,
        () -> properties("payment-test", Duration.ZERO, Duration.ofMinutes(2)));
    assertThrows(
        IllegalArgumentException.class,
        () -> properties("payment-test", Duration.ofHours(1), Duration.ZERO));
  }

  private PaymentTemporalProperties properties(
      String taskQueue, Duration processingWindow, Duration reconciliationInterval) {
    return new PaymentTemporalProperties(
        taskQueue,
        Duration.ofMinutes(30),
        processingWindow,
        reconciliationInterval,
        Duration.ofMinutes(2),
        Duration.ofMinutes(10),
        3);
  }
}
