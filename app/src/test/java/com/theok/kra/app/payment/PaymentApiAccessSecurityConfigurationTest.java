package com.theok.kra.app.payment;

import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import com.sun.net.httpserver.HttpServer;
import com.theok.kra.app.testsupport.payment.PaymentApplicationFixture;
import com.theok.kra.shell.payment.configuration.PaymentApiAccessMode;
import com.theok.kra.shell.payment.configuration.PaymentApiAccessProperties;
import com.theok.kra.shell.payment.configuration.PaymentApiAccessSecurityConfiguration;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.mock.env.MockEnvironment;
import org.testcontainers.DockerClientFactory;

class PaymentApiAccessSecurityConfigurationTest {
  @Test
  void trustedDemoRequiresExplicitTrustedProfile() {
    var environment = new MockEnvironment();
    environment.setActiveProfiles("payments");
    assertThrows(
        IllegalStateException.class,
        () ->
            new PaymentApiAccessSecurityConfiguration(
                new PaymentApiAccessProperties(PaymentApiAccessMode.TRUSTED_DEMO, "test-owner"),
                environment));
  }

  @Test
  void defaultOidcFailsWithoutIssuerOrDecoder() {
    assumeTrue(
        DockerClientFactory.instance().isDockerAvailable(),
        "requires Docker for PostgreSQL Testcontainers");
    try (var fixture = new PaymentApplicationFixture(false, List.of())) {
      var failure = assertThrows(Exception.class, fixture::start);
      Throwable cause = failure;
      var found = false;
      while (cause != null) {
        if (cause.getMessage() != null && cause.getMessage().contains("JwtDecoder")) found = true;
        cause = cause.getCause();
      }
      assertTrue(found, failure.toString());
    }
  }

  @Test
  void defaultOidcStartsWithIssuerAndNoTestDecoder() throws Exception {
    assumeTrue(
        DockerClientFactory.instance().isDockerAvailable(),
        "requires Docker for PostgreSQL Testcontainers");
    var issuer = startIssuer();
    var issuerUri = "http://127.0.0.1:" + issuer.getAddress().getPort();
    try (var fixture =
        new PaymentApplicationFixture(
            false,
            List.of("--spring.security.oauth2.resourceserver.jwt.issuer-uri=" + issuerUri))) {
      fixture.start();
    } finally {
      issuer.stop(0);
    }
  }

  private static HttpServer startIssuer() throws Exception {
    var issuer = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
    issuer.createContext(
        "/.well-known/openid-configuration",
        exchange -> {
          var issuerUri = "http://127.0.0.1:" + issuer.getAddress().getPort();
          var payload =
              ("{\"issuer\":\"" + issuerUri + "\",\"jwks_uri\":\"" + issuerUri + "/keys\"}")
                  .getBytes(StandardCharsets.UTF_8);
          exchange.getResponseHeaders().add("Content-Type", "application/json");
          exchange.sendResponseHeaders(200, payload.length);
          try (var body = exchange.getResponseBody()) {
            body.write(payload);
          }
        });
    issuer.createContext(
        "/keys",
        exchange -> {
          var payload = "{\"keys\":[]}".getBytes(StandardCharsets.UTF_8);
          exchange.getResponseHeaders().add("Content-Type", "application/json");
          exchange.sendResponseHeaders(200, payload.length);
          try (var body = exchange.getResponseBody()) {
            body.write(payload);
          }
        });
    issuer.start();
    return issuer;
  }
}
