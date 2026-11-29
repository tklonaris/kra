package com.theok.kra.shell.payment.workflow.temporal;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.theok.kra.shell.payment.configuration.PaymentTemporalProperties;
import com.theok.kra.shell.payment.workflow.operations.PaymentWorkflowActivityOperations;
import io.temporal.client.WorkflowClient;
import io.temporal.client.WorkflowClientOptions;
import io.temporal.common.converter.DefaultDataConverter;
import io.temporal.common.converter.JacksonJsonPayloadConverter;
import io.temporal.serviceclient.WorkflowServiceStubs;
import io.temporal.serviceclient.WorkflowServiceStubsOptions;
import io.temporal.worker.WorkerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.DependsOn;
import org.springframework.context.annotation.Profile;

@Configuration(proxyBeanMethods = false)
@Profile("payments")
@ConditionalOnProperty(value = "payments.worker.enabled", havingValue = "true")
public class PaymentTemporalConfiguration {
  @Bean(destroyMethod = "shutdown")
  WorkflowServiceStubs paymentTemporalService(@Value("${temporal.address}") String address) {
    return WorkflowServiceStubs.newServiceStubs(
        WorkflowServiceStubsOptions.newBuilder().setTarget(address).build());
  }

  @Bean
  WorkflowClient paymentWorkflowClient(
      WorkflowServiceStubs service,
      @Value("${temporal.namespace}") String namespace,
      ObjectMapper mapper) {
    var converter =
        DefaultDataConverter.newDefaultInstance()
            .withPayloadConverterOverrides(new JacksonJsonPayloadConverter(mapper));
    return WorkflowClient.newInstance(
        service,
        WorkflowClientOptions.newBuilder()
            .setNamespace(namespace)
            .setDataConverter(converter)
            .build());
  }

  @Bean(initMethod = "start", destroyMethod = "shutdown")
  @DependsOn("applicationSchemaMigrator")
  WorkerFactory paymentWorkerFactory(
      WorkflowClient client,
      PaymentTemporalProperties properties,
      PaymentWorkflowActivityOperations operations) {
    var factory = WorkerFactory.newInstance(client);
    var worker = factory.newWorker(properties.taskQueue());
    worker.registerWorkflowImplementationFactory(
        PaymentSagaWorkflow.class,
        () ->
            new PaymentWorkflowImpl(
                properties.activityStartToCloseTimeout(),
                properties.activityScheduleToCloseTimeout(),
                properties.activityMaximumAttempts(),
                properties.reconciliationInterval()));
    worker.registerActivitiesImplementations(
        new PaymentWorkflowActivitiesImpl(operations, properties.activityMaximumAttempts()));
    return factory;
  }
}
