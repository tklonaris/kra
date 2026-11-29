package com.theok.kra.app.testsupport.voucher;

import static com.theok.kra.shell.voucher.generated.jooq.Tables.VOUCHER;
import static com.theok.kra.shell.voucher.generated.jooq.Tables.VOUCHER_CLAIM;
import static com.theok.kra.shell.voucher.generated.jooq.Tables.VOUCHER_OUTBOX;

import com.theok.kra.app.testsupport.infrastructure.PostgresFixture;
import com.theok.kra.platform.database.TransactionalJooqExecutor;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.util.UUID;
import org.jooq.Condition;
import org.jooq.Table;
import org.testcontainers.postgresql.PostgreSQLContainer;

/** Database-only test operations for Voucher redemption scenarios. */
public final class VoucherRedemptionDatabase {
  private final TransactionalJooqExecutor jooq;
  private final PostgreSQLContainer postgres;

  public VoucherRedemptionDatabase(TransactionalJooqExecutor jooq, PostgreSQLContainer postgres) {
    this.jooq = jooq;
    this.postgres = postgres;
  }

  public void reset() {
    jooq.execute(
        dsl -> {
          dsl.deleteFrom(VOUCHER_OUTBOX).execute();
          dsl.deleteFrom(VOUCHER_CLAIM).execute();
          dsl.deleteFrom(VOUCHER).execute();
          return null;
        });
  }

  public int count(Table<?> table) {
    return jooq.execute(dsl -> dsl.fetchCount(table));
  }

  public int count(Table<?> table, Condition condition) {
    return jooq.execute(dsl -> dsl.fetchCount(table, condition));
  }

  public void insertInvalidVoucher() {
    jooq.execute(
        dsl ->
            dsl.insertInto(VOUCHER)
                .set(VOUCHER.ID, UUID.randomUUID())
                .set(VOUCHER.INITIAL_CAPACITY, 0)
                .set(VOUCHER.REMAINING, 0)
                .execute());
  }

  public void installClaimFinalisationFailure() throws SQLException {
    executeAsMigrator(
        """
        CREATE FUNCTION kra.fail_voucher_claim_finalisation() RETURNS trigger LANGUAGE plpgsql AS $$
        BEGIN
            RAISE EXCEPTION 'controlled redemption failure';
        END;
        $$;
        CREATE TRIGGER voucher_claim_finalisation_failure
            BEFORE UPDATE OF status ON kra.voucher_claim
            FOR EACH ROW EXECUTE FUNCTION kra.fail_voucher_claim_finalisation();
        """);
  }

  public void removeClaimFinalisationFailure() throws SQLException {
    executeAsMigrator(
        """
        DROP TRIGGER IF EXISTS voucher_claim_finalisation_failure ON kra.voucher_claim;
        DROP FUNCTION IF EXISTS kra.fail_voucher_claim_finalisation();
        """);
  }

  private void executeAsMigrator(String sql) throws SQLException {
    try (var connection =
            DriverManager.getConnection(
                PostgresFixture.jdbcUrl(postgres),
                PostgresFixture.MIGRATOR_USER,
                PostgresFixture.MIGRATOR_PASSWORD);
        var statement = connection.createStatement()) {
      statement.execute(sql);
    }
  }
}
