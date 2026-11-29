package com.theok.kra.shell.payment.workflow.temporal;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import com.theok.kra.platform.database.json.JooqJsonSupport;
import io.temporal.common.converter.DefaultDataConverter;
import io.temporal.common.converter.JacksonJsonPayloadConverter;
import java.time.Duration;
import org.junit.jupiter.api.Test;

class PaymentTemporalJsonContractTest {
  @Test
  void controlStateRequiresBothWaitDurations() {
    assertThrows(
        NullPointerException.class,
        () -> new PaymentWorkflowControlState(false, false, false, null, Duration.ZERO));
    assertThrows(
        NullPointerException.class,
        () -> new PaymentWorkflowControlState(false, false, false, Duration.ZERO, null));
  }

  @Test
  void controlStateRoundTripsThroughProductionJacksonConverter() {
    var converter =
        DefaultDataConverter.newDefaultInstance()
            .withPayloadConverterOverrides(
                new JacksonJsonPayloadConverter(JooqJsonSupport.objectMapper()));
    var state =
        new PaymentWorkflowControlState(
            false, true, true, Duration.ofSeconds(5), Duration.ofMinutes(2));
    var payload = converter.toPayload(state).orElseThrow();
    assertEquals(
        state,
        converter.fromPayload(
            payload, PaymentWorkflowControlState.class, PaymentWorkflowControlState.class));
  }
}
