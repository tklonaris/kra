package com.theok.kra.app.testsupport.payment;

import com.stripe.StripeClient;
import com.stripe.exception.StripeException;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;

@TestConfiguration(proxyBeanMethods = false)
public class PaymentWorkflowStripeTestConfiguration {
  @Bean
  PaymentWorkflowStripeFake paymentWorkflowStripeFake() throws StripeException {
    return new PaymentWorkflowStripeFake();
  }

  @Bean
  @Primary
  StripeClient paymentWorkflowStripeClient(PaymentWorkflowStripeFake fake) {
    return fake.client();
  }
}
