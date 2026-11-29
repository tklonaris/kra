package com.theok.kra.shell.payment.messaging;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.theok.kra.shell.payment.persistence.delivery.PaymentConsumerEventPersister;
import java.util.Map;
import java.util.UUID;
import org.springframework.amqp.AmqpRejectAndDontRequeueException;
import org.springframework.amqp.core.AcknowledgeMode;
import org.springframework.amqp.core.Binding;
import org.springframework.amqp.core.BindingBuilder;
import org.springframework.amqp.core.FanoutExchange;
import org.springframework.amqp.core.Message;
import org.springframework.amqp.core.Queue;
import org.springframework.amqp.rabbit.config.RetryInterceptorBuilder;
import org.springframework.amqp.rabbit.config.SimpleRabbitListenerContainerFactory;
import org.springframework.amqp.rabbit.connection.ConnectionFactory;
import org.springframework.amqp.rabbit.retry.MessageRecoverer;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Profile;

@Configuration(proxyBeanMethods = false)
@Profile("payments")
@ConditionalOnProperty(value = "payments.worker.enabled", havingValue = "true")
public class PaymentRabbitConfiguration {
  @Bean
  FanoutExchange paymentEventsExchange() {
    return new FanoutExchange("kra.payment.events", true, false);
  }

  @Bean
  FanoutExchange paymentDeadLetterExchange() {
    return new FanoutExchange("kra.payment.events.dlx", true, false);
  }

  @Bean
  Queue paymentWorkflowQueue() {
    return new Queue(
        "kra.payment.workflow.v1",
        true,
        false,
        false,
        Map.of("x-dead-letter-exchange", "kra.payment.events.dlx"));
  }

  @Bean
  Queue paymentWorkflowDlq() {
    return new Queue("kra.payment.workflow.v1.dlq", true);
  }

  @Bean
  Binding paymentWorkflowBinding(
      @Qualifier("paymentWorkflowQueue") Queue queue,
      @Qualifier("paymentEventsExchange") FanoutExchange exchange) {
    return BindingBuilder.bind(queue).to(exchange);
  }

  @Bean
  Binding paymentWorkflowDlqBinding(
      @Qualifier("paymentWorkflowDlq") Queue queue,
      @Qualifier("paymentDeadLetterExchange") FanoutExchange exchange) {
    return BindingBuilder.bind(queue).to(exchange);
  }

  @Bean
  SimpleRabbitListenerContainerFactory paymentRabbitListenerContainerFactory(
      ConnectionFactory connectionFactory,
      PaymentConsumerEventPersister eventPersister,
      ObjectMapper objectMapper) {
    var factory = new SimpleRabbitListenerContainerFactory();
    factory.setConnectionFactory(connectionFactory);
    factory.setAcknowledgeMode(AcknowledgeMode.AUTO);
    factory.setDefaultRequeueRejected(true);
    factory.setConcurrentConsumers(1);
    factory.setMaxConcurrentConsumers(1);
    factory.setAdviceChain(
        RetryInterceptorBuilder.stateless()
            .maxRetries(3)
            .backOffOptions(250, 2.0, 5_000)
            .recoverer(new PaymentDlqRecoverer(eventPersister, objectMapper))
            .build());
    return factory;
  }

  private record PaymentDlqRecoverer(PaymentConsumerEventPersister events, ObjectMapper mapper)
      implements MessageRecoverer {
    @Override
    public void recover(Message message, Throwable cause) {
      var eventId = paymentConsumerEventIdOrNull(message, mapper);
      if (eventId != null) events.requestDlq(eventId, cause.getMessage());
      throw new AmqpRejectAndDontRequeueException(
          "Payment consumer event exhausted retries", cause);
    }
  }

  public static UUID paymentConsumerEventIdOrNull(Message message, ObjectMapper mapper) {
    try {
      return UUID.fromString(mapper.readTree(message.getBody()).required("eventId").asText());
    } catch (Exception ignored) {
      return null;
    }
  }
}
