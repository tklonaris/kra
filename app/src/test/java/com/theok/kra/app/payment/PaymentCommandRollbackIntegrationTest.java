package com.theok.kra.app.payment;

import static com.theok.kra.shell.payment.generated.jooq.Tables.PAYMENT_OUTBOX;
import static com.theok.kra.shell.payment.generated.jooq.Tables.PAYMENT_REQUEST;
import static com.theok.kra.shell.payment.generated.jooq.Tables.PAYMENT_REQUEST_LIFECYCLE_EVENT;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.theok.kra.app.testsupport.payment.PaymentApplicationFixture;
import com.theok.kra.core.payment.domain.PaymentOwnerId;
import com.theok.kra.core.payment.domain.PaymentSpec;
import com.theok.kra.core.payment.dto.PaymentRequestAcceptance;
import com.theok.kra.platform.database.TransactionalJooqExecutor;
import com.theok.kra.shell.payment.commands.PaymentCommands;
import com.theok.kra.shell.payment.configuration.PaymentTemporalProperties;
import com.theok.kra.shell.payment.persistence.request.PaymentRequestPersister;
import java.util.UUID;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.testcontainers.DockerClientFactory;

/** Confirms a persistence failure after insertion rolls back the whole payment command. */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class PaymentCommandRollbackIntegrationTest {
  private final PaymentApplicationFixture fixture =
      new PaymentApplicationFixture(UnexpectedPersistenceFailureConfiguration.class);

  @BeforeAll
  void startApplication() throws Exception {
    assumeTrue(DockerClientFactory.instance().isDockerAvailable(), "requires Docker");
    fixture.start();
  }

  @AfterAll
  void stopApplication() {
    fixture.close();
  }

  @Test
  void unexpectedIllegalArgumentAfterRequestInsertionRollsBackEveryWrite() throws Exception {
    fixture.database().reset();
    var spec =
        new PaymentCommands.SubmitRequestSpec(
            fixture.paymentOwner(), UUID.randomUUID(), UUID.randomUUID(), 100, "AUD");

    assertThrows(IllegalArgumentException.class, () -> fixture.commands().submitRequest(spec));

    fixture
        .jooq()
        .execute(
            dsl -> {
              assertEquals(0, dsl.fetchCount(PAYMENT_REQUEST));
              assertEquals(0, dsl.fetchCount(PAYMENT_REQUEST_LIFECYCLE_EVENT));
              assertEquals(0, dsl.fetchCount(PAYMENT_OUTBOX));
              return null;
            });
  }

  @TestConfiguration(proxyBeanMethods = false)
  static class UnexpectedPersistenceFailureConfiguration {
    @Bean
    @Primary
    PaymentRequestPersister failingPaymentRequestPersister(
        TransactionalJooqExecutor jooq, ObjectMapper mapper, PaymentTemporalProperties timing) {
      return new PaymentRequestPersister(jooq, mapper, timing) {
        @Override
        public PaymentRequestAcceptance accept(
            UUID idempotencyKey, PaymentOwnerId ownerId, PaymentSpec spec) {
          super.accept(idempotencyKey, ownerId, spec);
          throw new IllegalArgumentException("simulated persistence failure after insertion");
        }
      };
    }
  }
}
