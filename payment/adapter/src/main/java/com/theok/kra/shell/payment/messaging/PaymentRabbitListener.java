package com.theok.kra.shell.payment.messaging;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.theok.kra.shell.payment.persistence.delivery.PaymentConsumerEvent;
import com.theok.kra.shell.payment.persistence.delivery.PaymentConsumerEventPersister;
import com.theok.kra.shell.payment.persistence.delivery.PaymentEventType;
import java.io.IOException;
import java.util.UUID;
import org.springframework.amqp.AmqpRejectAndDontRequeueException;
import org.springframework.amqp.rabbit.annotation.RabbitListener;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Component;

@Component
@Profile("payments")
@ConditionalOnProperty(value = "payments.worker.enabled", havingValue = "true")
public class PaymentRabbitListener {
  private final ObjectMapper objectMapper;
  private final PaymentConsumerEventPersister eventPersister;
  private final PaymentWorkflowDispatcher dispatcher;

  public PaymentRabbitListener(
      ObjectMapper objectMapper,
      PaymentConsumerEventPersister eventPersister,
      PaymentWorkflowDispatcher dispatcher) {
    this.objectMapper = objectMapper;
    this.eventPersister = eventPersister;
    this.dispatcher = dispatcher;
  }

  @RabbitListener(
      queues = "kra.payment.workflow.v1",
      containerFactory = "paymentRabbitListenerContainerFactory")
  public void consume(String body) {
    var event = parse(body);
    switch (eventPersister.receive(event)) {
      case ACCEPTED, SKIPPED -> {}
      case DLQ_REQUESTED ->
          throw new AmqpRejectAndDontRequeueException(
              "Payment consumer event already requested for DLQ");
      case PENDING -> {
        if (event.eventType().wakesSaga()) {
          dispatcher.dispatch(event);
          eventPersister.accepted(event.consumerEventId());
        } else {
          eventPersister.skipped(event.consumerEventId());
        }
      }
    }
  }

  private PaymentConsumerEvent parse(String body) {
    try {
      var json = objectMapper.readTree(body);
      var payment = json.path("paymentId");
      var stripe = json.path("stripeEventId");
      return new PaymentConsumerEvent(
          UUID.fromString(json.required("eventId").asText()),
          UUID.fromString(json.required("paymentRequestId").asText()),
          payment.isMissingNode() || payment.isNull() ? null : UUID.fromString(payment.asText()),
          PaymentEventType.fromEventName(json.required("eventType").asText()),
          stripe.isMissingNode() || stripe.isNull() ? null : stripe.asText());
    } catch (IOException exception) {
      throw new IllegalArgumentException("Invalid payment consumer event", exception);
    }
  }
}
