package com.theok.kra.shell.payment.configuration;

import com.theok.kra.core.payment.domain.PaymentOwnerId;
import com.theok.kra.shell.payment.controller.PaymentOwnerResolver;
import java.util.Arrays;
import java.util.Set;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Profile;
import org.springframework.core.annotation.Order;
import org.springframework.core.env.Environment;
import org.springframework.security.config.Customizer;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configuration.EnableWebSecurity;
import org.springframework.security.config.annotation.web.configurers.AbstractHttpConfigurer;
import org.springframework.security.web.SecurityFilterChain;

/** Feature-specific MVC policy: Stripe ingress is public; customer endpoints are not. */
@Configuration(proxyBeanMethods = false)
@EnableWebSecurity
@Profile("payments")
public class PaymentApiAccessSecurityConfiguration {
  private static final Set<String> TRUSTED_DEMO_PROFILES = Set.of("local", "test");

  private final PaymentApiAccessProperties properties;

  public PaymentApiAccessSecurityConfiguration(
      PaymentApiAccessProperties properties, Environment environment) {
    this.properties = properties;
    if (properties.mode() == PaymentApiAccessMode.TRUSTED_DEMO
        && Arrays.stream(environment.getActiveProfiles())
            .noneMatch(TRUSTED_DEMO_PROFILES::contains)) {
      throw new IllegalStateException(
          "payments.api-access.mode=trusted-demo requires an explicit local or test Spring profile");
    }
  }

  @Bean
  PaymentOwnerResolver paymentOwnerResolver() {
    return switch (properties.mode()) {
      case TRUSTED_DEMO -> ignored -> new PaymentOwnerId(properties.trustedDemoOwnerId());
      case OIDC ->
          jwt -> {
            if (jwt == null) {
              throw new IllegalStateException("Authenticated JWT is required");
            }
            var issuer = jwt.getClaimAsString("iss");
            var subject = jwt.getClaimAsString("sub");
            if (issuer == null || subject == null) {
              throw new IllegalStateException("JWT issuer and subject are required");
            }
            return new PaymentOwnerId(issuer + "|" + subject);
          };
    };
  }

  @Bean
  @Order(1)
  SecurityFilterChain paymentApiSecurityFilterChain(HttpSecurity http) throws Exception {
    http.securityMatcher(
            "/payment-requests/**",
            "/internal/payment-requests/**",
            "/payment-requests/stripe/webhook")
        .csrf(AbstractHttpConfigurer::disable)
        .authorizeHttpRequests(
            requests -> {
              requests.requestMatchers("/payment-requests/stripe/webhook").permitAll();
              requests
                  .requestMatchers("/internal/payment-requests/**")
                  .hasAuthority("SCOPE_payments:retry");
              if (properties.mode() == PaymentApiAccessMode.TRUSTED_DEMO) {
                requests.anyRequest().permitAll();
              } else {
                requests.anyRequest().authenticated();
              }
            });
    if (properties.mode() == PaymentApiAccessMode.OIDC) {
      http.oauth2ResourceServer(resourceServer -> resourceServer.jwt(Customizer.withDefaults()));
    }
    return http.build();
  }
}
