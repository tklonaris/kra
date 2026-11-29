package com.theok.kra.shell.payment.configuration;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/** Selects the explicit access boundary for customer-facing payment endpoints. */
@ConfigurationProperties("payments.api-access")
public record PaymentApiAccessProperties(
    @DefaultValue("OIDC") PaymentApiAccessMode mode,
    @DefaultValue("local-demo-owner") String trustedDemoOwnerId) {}
