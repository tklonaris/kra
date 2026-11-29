package com.theok.kra.app.voucher;

import static com.theok.kra.shell.voucher.generated.jooq.Tables.VOUCHER_CLAIM;
import static com.theok.kra.shell.voucher.generated.jooq.Tables.VOUCHER_OUTBOX;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import com.theok.kra.app.JavaReferenceArchitectureApplication;
import com.theok.kra.app.testsupport.infrastructure.PostgresFixture;
import com.theok.kra.app.testsupport.voucher.VoucherRedemptionDatabase;
import com.theok.kra.core.voucher.domain.RedemptionOutcome;
import com.theok.kra.core.voucher.domain.RedemptionStatus;
import com.theok.kra.core.voucher.domain.RejectionReason;
import com.theok.kra.platform.database.TransactionalJooqExecutor;
import com.theok.kra.shell.voucher.commands.VoucherCreationCommands;
import com.theok.kra.shell.voucher.commands.VoucherRedemptionCommands;
import com.theok.kra.shell.voucher.queries.VoucherQueries;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.springframework.boot.WebApplicationType;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.context.ConfigurableApplicationContext;
import org.testcontainers.DockerClientFactory;
import org.testcontainers.postgresql.PostgreSQLContainer;

@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class VoucherRedemptionIntegrationTest {
  private final PostgreSQLContainer postgres = new PostgreSQLContainer("postgres:18.6");
  private ConfigurableApplicationContext context;
  private VoucherRedemptionCommands redemptionCommands;
  private VoucherCreationCommands creationCommands;
  private VoucherQueries queries;
  private VoucherRedemptionDatabase database;

  @BeforeAll
  void startApplication() throws Exception {
    assumeTrue(
        DockerClientFactory.instance().isDockerAvailable(),
        "requires Docker for PostgreSQL Testcontainers");
    postgres.start();
    PostgresFixture.bootstrap(postgres);
    PostgresFixture.migrate(postgres);
    context =
        new SpringApplicationBuilder(JavaReferenceArchitectureApplication.class)
            .web(WebApplicationType.NONE)
            .run(
                "--spring.datasource.url=" + PostgresFixture.jdbcUrl(postgres),
                "--spring.datasource.username=" + PostgresFixture.APP_USER,
                "--spring.datasource.password=" + PostgresFixture.APP_PASSWORD,
                "--spring.datasource.hikari.minimum-idle=0",
                "--spring.liquibase.enabled=false");
    redemptionCommands = context.getBean(VoucherRedemptionCommands.class);
    creationCommands = context.getBean(VoucherCreationCommands.class);
    queries = context.getBean(VoucherQueries.class);
    database =
        new VoucherRedemptionDatabase(context.getBean(TransactionalJooqExecutor.class), postgres);
  }

  @AfterAll
  void stopApplication() {
    if (context != null) context.close();
    postgres.stop();
  }

  @BeforeEach
  void resetDatabase() {
    database.reset();
  }

  @Test
  void concurrentFinalRedemptionsAllowOneSuccess() throws Exception {
    var voucher = creationCommands.create(new VoucherCreationCommands.CreateSpec(1));
    var outcomes = concurrentRedemptions(voucher.id(), false);
    assertEquals(
        1,
        outcomes.stream()
            .filter(outcome -> outcome.status() == RedemptionStatus.SUCCEEDED)
            .count());
    assertEquals(0, queries.details(voucher.id()).remaining());
    assertEquals(1, database.count(VOUCHER_CLAIM, VOUCHER_CLAIM.STATUS.eq("SUCCEEDED")));
    assertEquals(1, database.count(VOUCHER_OUTBOX));
    assertTrue(queries.details(voucher.id()).remaining() >= 0);
  }

  @Test
  void concurrentDuplicateRequestsPerformOneRedemption() throws Exception {
    var voucher = creationCommands.create(new VoucherCreationCommands.CreateSpec(2));
    var requestId = UUID.randomUUID();
    var outcomes = concurrentRedemptions(voucher.id(), requestId);
    assertTrue(
        outcomes.stream()
            .allMatch(
                outcome ->
                    outcome.equals(
                        new RedemptionOutcome(
                            requestId, voucher.id(), RedemptionStatus.SUCCEEDED))));
    assertEquals(1, queries.details(voucher.id()).remaining());
    assertEquals(1, database.count(VOUCHER_CLAIM));
    assertEquals(1, database.count(VOUCHER_OUTBOX));
  }

  @Test
  void conflictingIdempotencyKeyDoesNotConsumeAnotherVoucher() {
    var first = creationCommands.create(new VoucherCreationCommands.CreateSpec(1));
    var second = creationCommands.create(new VoucherCreationCommands.CreateSpec(1));
    var requestId = UUID.randomUUID();
    assertEquals(
        new RedemptionOutcome(requestId, first.id(), RedemptionStatus.SUCCEEDED),
        redeem(requestId, first.id()));
    assertEquals(
        new RedemptionOutcome(
            requestId,
            second.id(),
            RedemptionStatus.REJECTED,
            RejectionReason.IDEMPOTENCY_CONFLICT),
        redeem(requestId, second.id()));
    assertEquals(1, queries.details(second.id()).remaining());
  }

  @Test
  void rejectedOutcomeRemainsStableForRetries() {
    var voucher = creationCommands.create(new VoucherCreationCommands.CreateSpec(1));
    redeem(UUID.randomUUID(), voucher.id());
    var requestId = UUID.randomUUID();
    var first = redeem(requestId, voucher.id());
    assertEquals(
        new RedemptionOutcome(
            requestId, voucher.id(), RedemptionStatus.REJECTED, RejectionReason.CAPACITY_EXHAUSTED),
        first);
    assertEquals(first, redeem(requestId, voucher.id()));
    assertEquals(1, database.count(VOUCHER_CLAIM, VOUCHER_CLAIM.STATUS.eq("REJECTED")));
  }

  @Test
  void unknownVoucherRejectionIsPersistedForRetries() {
    var requestId = UUID.randomUUID();
    var voucherId = UUID.randomUUID();
    var first = redeem(requestId, voucherId);
    assertEquals(
        new RedemptionOutcome(
            requestId, voucherId, RedemptionStatus.REJECTED, RejectionReason.VOUCHER_NOT_FOUND),
        first);
    assertEquals(first, redeem(requestId, voucherId));
    assertEquals(1, database.count(VOUCHER_CLAIM));
    assertEquals(0, database.count(VOUCHER_OUTBOX));
  }

  @Test
  void rollbackRemovesPendingClaimAndRestoresCapacity() throws Exception {
    var voucher = creationCommands.create(new VoucherCreationCommands.CreateSpec(1));
    var requestId = UUID.randomUUID();
    database.installClaimFinalisationFailure();
    try {
      assertThrows(Exception.class, () -> redeem(requestId, voucher.id()));
      assertEquals(1, queries.details(voucher.id()).remaining());
      assertEquals(0, database.count(VOUCHER_CLAIM));
      assertEquals(0, database.count(VOUCHER_OUTBOX));
    } finally {
      database.removeClaimFinalisationFailure();
    }
    assertEquals(
        new RedemptionOutcome(requestId, voucher.id(), RedemptionStatus.SUCCEEDED),
        redeem(requestId, voucher.id()));
  }

  @Test
  void databaseRejectsInvalidVoucherCapacity() {
    assertThrows(Exception.class, database::insertInvalidVoucher);
  }

  private RedemptionOutcome redeem(UUID requestId, UUID voucherId) {
    return redemptionCommands.redeem(
        new VoucherRedemptionCommands.RedeemSpec(requestId, voucherId));
  }

  private List<RedemptionOutcome> concurrentRedemptions(UUID voucherId, boolean duplicate)
      throws Exception {
    return concurrentRedemptions(voucherId, duplicate ? UUID.randomUUID() : null);
  }

  private List<RedemptionOutcome> concurrentRedemptions(UUID voucherId, UUID sharedRequestId)
      throws Exception {
    try (var executor = Executors.newVirtualThreadPerTaskExecutor()) {
      var futures = new ArrayList<Future<RedemptionOutcome>>();
      for (var index = 0; index < 24; index++) {
        futures.add(
            executor.submit(
                () ->
                    redeem(
                        sharedRequestId == null ? UUID.randomUUID() : sharedRequestId, voucherId)));
      }
      var outcomes = new ArrayList<RedemptionOutcome>();
      for (var future : futures) outcomes.add(future.get());
      return outcomes;
    }
  }
}
