package com.theok.kra.shell.payment.messaging;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import com.theok.kra.platform.database.json.JooqJsonSupport;
import java.nio.charset.StandardCharsets;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.amqp.core.Message;

class PaymentRabbitConfigurationTest {
  @Test
  void extractsConsumerEventIdFromValidPaymentEvent() {
    var mapper = JooqJsonSupport.objectMapper();
    var consumerEventId = UUID.randomUUID();
    var body = mapper.createObjectNode().put("eventId", consumerEventId.toString()).toString();
    assertEquals(
        consumerEventId,
        PaymentRabbitConfiguration.paymentConsumerEventIdOrNull(
            new Message(body.getBytes(StandardCharsets.UTF_8)), mapper));
  }

  @Test
  void malformedBrokerMessageHasNoEventId() {
    var mapper = JooqJsonSupport.objectMapper();
    assertNull(
        PaymentRabbitConfiguration.paymentConsumerEventIdOrNull(
            new Message("not-json".getBytes(StandardCharsets.UTF_8)), mapper));
  }
}
