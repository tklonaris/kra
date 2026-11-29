package com.theok.kra.shell.payment.configuration.stripe;

import com.stripe.StripeClient;
import com.theok.kra.shell.payment.crypto.ClientSecretCipher;
import com.theok.kra.shell.payment.workflow.stripe.StripePaymentGateway;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Profile;

@Configuration(proxyBeanMethods = false)
@Profile("payments")
public class PaymentStripeConfiguration {
  @Bean
  ClientSecretCipher clientSecretCipher(PaymentStripeProperties properties) {
    return new ClientSecretCipher(properties.decodedEncryptionKey());
  }

  @Bean
  StripeClient stripeClient(PaymentStripeProperties properties) {
    return StripeClient.builder().setApiKey(properties.secretKey()).build();
  }

  @Bean
  StripePaymentGateway stripePaymentGateway(StripeClient client) {
    return new StripePaymentGateway(client);
  }
}
