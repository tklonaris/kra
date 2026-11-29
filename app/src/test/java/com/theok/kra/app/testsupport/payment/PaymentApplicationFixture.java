package com.theok.kra.app.testsupport.payment;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.theok.kra.app.JavaReferenceArchitectureApplication;
import com.theok.kra.app.testsupport.infrastructure.PostgresFixture;
import com.theok.kra.core.payment.domain.PaymentOwnerId;
import com.theok.kra.platform.database.TransactionalJooqExecutor;
import com.theok.kra.shell.payment.commands.PaymentCommands;
import com.theok.kra.shell.payment.commands.PaymentWebhookCommands;
import com.theok.kra.shell.payment.configuration.PaymentApiAccessMode;
import com.theok.kra.shell.payment.persistence.coordination.PaymentWorkflowPersister;
import com.theok.kra.shell.payment.persistence.delivery.PaymentConsumerEventPersister;
import jakarta.servlet.Filter;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import org.springframework.boot.WebApplicationType;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.web.server.context.WebServerApplicationContext;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.testcontainers.postgresql.PostgreSQLContainer;

/** Application and PostgreSQL setup shared by focused payment integration tests. */
public final class PaymentApplicationFixture implements AutoCloseable {
  private final WebApplicationType webApplicationType;
  private final PaymentApiAccessMode accessModeOverride;
  private final PaymentOwnerId trustedDemoOwnerOverride;
  private final boolean includeTestDecoder;
  private final List<String> additionalArguments;
  private Class<?> additionalTestConfiguration;
  private final PostgreSQLContainer postgres = new PostgreSQLContainer("postgres:18.6");
  private ConfigurableApplicationContext context;
  private PaymentCommands commands;
  private PaymentWebhookCommands webhookCommands;
  private PaymentConsumerEventPersister eventPersister;
  private TransactionalJooqExecutor jooq;
  private PaymentWorkflowPersister workflowTransactions;
  private PaymentDatabaseFixture database;
  private ObjectMapper objectMapper;
  private String applicationUrl;

  public PaymentApplicationFixture() {
    this(WebApplicationType.NONE, null, new PaymentOwnerId("test-payment-owner"), true, List.of());
  }

  public PaymentApplicationFixture(Class<?> additionalTestConfiguration) {
    this();
    this.additionalTestConfiguration = additionalTestConfiguration;
  }

  public PaymentApplicationFixture(WebApplicationType webApplicationType) {
    this(webApplicationType, null, new PaymentOwnerId("test-payment-owner"), true, List.of());
  }

  public static PaymentApplicationFixture trustedDemoHttp() {
    return new PaymentApplicationFixture(
        WebApplicationType.SERVLET, PaymentApiAccessMode.TRUSTED_DEMO, null, true, List.of());
  }

  public PaymentApplicationFixture(boolean includeTestDecoder, List<String> additionalArguments) {
    this(
        WebApplicationType.NONE,
        null,
        new PaymentOwnerId("test-payment-owner"),
        includeTestDecoder,
        additionalArguments);
  }

  private PaymentApplicationFixture(
      WebApplicationType webApplicationType,
      PaymentApiAccessMode accessModeOverride,
      PaymentOwnerId trustedDemoOwnerOverride,
      boolean includeTestDecoder,
      List<String> additionalArguments) {
    this.webApplicationType = webApplicationType;
    this.accessModeOverride = accessModeOverride;
    this.trustedDemoOwnerOverride = trustedDemoOwnerOverride;
    this.includeTestDecoder = includeTestDecoder;
    this.additionalArguments = List.copyOf(additionalArguments);
  }

  public PaymentOwnerId paymentOwner() {
    return trustedDemoOwnerOverride == null
        ? new PaymentOwnerId("local-demo-owner")
        : trustedDemoOwnerOverride;
  }

  public PostgreSQLContainer postgres() {
    return postgres;
  }

  public PaymentCommands commands() {
    return commands;
  }

  public PaymentWebhookCommands webhookCommands() {
    return webhookCommands;
  }

  public PaymentConsumerEventPersister eventPersister() {
    return eventPersister;
  }

  public TransactionalJooqExecutor jooq() {
    return jooq;
  }

  public PaymentWorkflowPersister workflowTransactions() {
    return workflowTransactions;
  }

  public PaymentDatabaseFixture database() {
    return database;
  }

  public ObjectMapper objectMapper() {
    return objectMapper;
  }

  public String applicationUrl() {
    return applicationUrl;
  }

  public void start() throws Exception {
    postgres.start();
    PostgresFixture.bootstrap(postgres);
    PostgresFixture.migrate(postgres);
    var arguments = new ArrayList<String>();
    arguments.add("--spring.datasource.url=" + PostgresFixture.jdbcUrl(postgres));
    arguments.add("--spring.datasource.username=" + PostgresFixture.APP_USER);
    arguments.add("--spring.datasource.password=" + PostgresFixture.APP_PASSWORD);
    arguments.add("--spring.datasource.hikari.minimum-idle=0");
    arguments.add("--spring.liquibase.enabled=false");
    arguments.add("--payments.stripe.secret-key=sk_test_unused");
    arguments.add("--payments.stripe.webhook-secret=whsec_test_unused");
    arguments.add(
        "--payments.stripe.client-secret-encryption-key="
            + Base64.getEncoder().encodeToString(new byte[32]));
    arguments.add("--payments.worker.enabled=false");
    if (accessModeOverride == PaymentApiAccessMode.TRUSTED_DEMO) {
      arguments.add("--payments.api-access.mode=trusted-demo");
      if (trustedDemoOwnerOverride != null) {
        arguments.add(
            "--payments.api-access.trusted-demo-owner-id=" + trustedDemoOwnerOverride.value());
      }
    } else if (accessModeOverride == PaymentApiAccessMode.OIDC) {
      arguments.add("--payments.api-access.mode=oidc");
    }
    arguments.addAll(additionalArguments);
    if (webApplicationType != WebApplicationType.NONE) arguments.add("--server.port=0");

    var application = new SpringApplicationBuilder(JavaReferenceArchitectureApplication.class);
    if (includeTestDecoder) application.sources(PaymentApiAccessTestConfiguration.class);
    if (additionalTestConfiguration != null) application.sources(additionalTestConfiguration);
    context =
        application
            .profiles("payments", "test")
            .web(webApplicationType)
            .run(arguments.toArray(String[]::new));
    commands = context.getBean(PaymentCommands.class);
    webhookCommands = context.getBean(PaymentWebhookCommands.class);
    eventPersister = context.getBean(PaymentConsumerEventPersister.class);
    jooq = context.getBean(TransactionalJooqExecutor.class);
    workflowTransactions = context.getBean(PaymentWorkflowPersister.class);
    database = new PaymentDatabaseFixture(jooq, postgres);
    objectMapper = context.getBean(ObjectMapper.class);
    if (webApplicationType != WebApplicationType.NONE) {
      applicationUrl =
          "http://localhost:" + ((WebServerApplicationContext) context).getWebServer().getPort();
    }
  }

  @Override
  public void close() {
    if (context != null) context.close();
    postgres.stop();
  }

  /** Supplies deterministic test JWTs without an external OIDC provider. */
  @TestConfiguration(proxyBeanMethods = false)
  public static class PaymentApiAccessTestConfiguration {
    @Bean
    Filter requestThreadProbe() {
      return (request, response, chain) -> {
        ((jakarta.servlet.http.HttpServletResponse) response)
            .setHeader(
                "X-Test-Virtual-Thread", Boolean.toString(Thread.currentThread().isVirtual()));
        chain.doFilter(request, response);
      };
    }

    @Bean
    JwtDecoder paymentApiAccessTestJwtDecoder() {
      return token -> {
        var jwt =
            Jwt.withTokenValue(token)
                .header("alg", "none")
                .issuer("https://issuer.test/kra")
                .subject(token);
        if (token.equals("payment-operator")) jwt.claim("scope", "payments:retry");
        return jwt.build();
      };
    }
  }
}
