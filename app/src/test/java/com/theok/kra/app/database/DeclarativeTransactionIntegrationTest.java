package com.theok.kra.app.database;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import com.theok.kra.app.JavaReferenceArchitectureApplication;
import com.theok.kra.platform.database.TransactionalJooqExecutor;
import java.sql.SQLException;
import org.jooq.exception.DataAccessException;
import org.jooq.impl.DSL;
import org.junit.jupiter.api.Test;
import org.springframework.boot.WebApplicationType;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;
import org.testcontainers.DockerClientFactory;
import org.testcontainers.postgresql.PostgreSQLContainer;

class DeclarativeTransactionIntegrationTest {
  @Test
  void declarativeTransactionSharesJdbcConnectionWithJooqAndRollsBack() {
    assumeTrue(
        DockerClientFactory.instance().isDockerAvailable(),
        "requires Docker for PostgreSQL Testcontainers");
    try (var postgres = new PostgreSQLContainer("postgres:18.6")) {
      postgres.start();
      try (var context =
          new SpringApplicationBuilder(
                  JavaReferenceArchitectureApplication.class, TransactionProbeConfiguration.class)
              .web(WebApplicationType.NONE)
              .run(
                  "--spring.datasource.url=" + postgres.getJdbcUrl(),
                  "--spring.datasource.username=" + postgres.getUsername(),
                  "--spring.datasource.password=" + postgres.getPassword(),
                  "--spring.liquibase.enabled=false")) {
        var probe = context.getBean(TransactionProbe.class);
        var jooq = context.getBean(TransactionalJooqExecutor.class);
        assertEquals(1, probe.writeThenRead());
        assertEquals(1, probe.detectsStaleOptimisticUpdate());
        var timeoutStarted = System.nanoTime();
        var timeoutFailure = assertThrows(DataAccessException.class, probe::slowJooqStatement);
        assertEquals(
            "57014", assertInstanceOf(SQLException.class, timeoutFailure.getCause()).getSQLState());
        assertTrue(java.time.Duration.ofNanos(System.nanoTime() - timeoutStarted).toSeconds() < 3);
        jooq.execute(
            dsl ->
                dsl.query("CREATE TABLE transaction_rollback_probe (id integer primary key)")
                    .execute());
        try {
          assertThrows(TransactionProbeFailure.class, probe::writeThenRollback);
          int rows = jooq.execute(dsl -> dsl.fetchCount(DSL.table("transaction_rollback_probe")));
          assertEquals(0, rows);
        } finally {
          jooq.execute(
              dsl -> dsl.query("DROP TABLE IF EXISTS transaction_rollback_probe").execute());
        }
      }
    }
  }

  @Configuration(proxyBeanMethods = false)
  static class TransactionProbeConfiguration {
    @Bean
    TransactionProbe transactionProbe(JdbcTemplate jdbc, TransactionalJooqExecutor jooq) {
      return new TransactionProbe(jdbc, jooq);
    }
  }

  static class TransactionProbe {
    private final JdbcTemplate jdbc;
    private final TransactionalJooqExecutor jooq;

    TransactionProbe(JdbcTemplate jdbc, TransactionalJooqExecutor jooq) {
      this.jdbc = jdbc;
      this.jooq = jooq;
    }

    @Transactional
    public int writeThenRead() {
      jooq.execute(
          dsl ->
              dsl.query(
                      "CREATE TEMPORARY TABLE transaction_probe (id integer primary key) ON COMMIT DROP")
                  .execute());
      jdbc.update("INSERT INTO transaction_probe (id) VALUES (1)");
      return jooq.execute(dsl -> dsl.fetchCount(DSL.table("transaction_probe")));
    }

    @Transactional
    public int detectsStaleOptimisticUpdate() {
      jdbc.execute(
          "CREATE TEMPORARY TABLE versioned_transaction_probe (id integer primary key, value integer not null, version bigint not null) ON COMMIT DROP");
      jdbc.update("INSERT INTO versioned_transaction_probe (id, value, version) VALUES (1, 1, 0)");
      var updated =
          jooq.execute(
              dsl ->
                  dsl.query(
                          "UPDATE versioned_transaction_probe SET value = 2, version = 1 WHERE id = 1 AND version = 0")
                      .execute());
      var stale =
          jdbc.update(
              "UPDATE versioned_transaction_probe SET value = 3, version = 1 WHERE id = 1 AND version = 0");
      assertEquals(0, stale);
      return updated;
    }

    @Transactional
    public void writeThenRollback() {
      jdbc.update("INSERT INTO transaction_rollback_probe (id) VALUES (1)");
      throw new TransactionProbeFailure();
    }

    @Transactional(timeout = 1)
    public void slowJooqStatement() {
      jooq.execute(dsl -> dsl.query("SELECT pg_sleep(3)").execute());
    }
  }

  static class TransactionProbeFailure extends RuntimeException {}
}
