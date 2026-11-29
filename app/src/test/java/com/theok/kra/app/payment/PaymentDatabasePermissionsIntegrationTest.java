package com.theok.kra.app.payment;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import com.theok.kra.app.testsupport.infrastructure.PostgresFixture;
import com.theok.kra.app.testsupport.payment.PaymentWorkflowPersistenceTestSupport;
import com.theok.kra.shell.payment.persistence.lifecycle.PaymentLifecycleEventType;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;

/** Verifies least-privilege permissions owned by payment and shared CDC migrations. */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class PaymentDatabasePermissionsIntegrationTest extends PaymentWorkflowPersistenceTestSupport {
  @Test
  void cdcStateRoleCanUpsertSharedDebeziumOffsets() throws SQLException {
    var offsetId = UUID.randomUUID().toString();
    var sql =
        """
        INSERT INTO kra.debezium_offset_storage
            (id, offset_key, offset_val, record_insert_ts, record_insert_seq)
        VALUES (?, ?, ?, CURRENT_TIMESTAMP, ?)
        ON CONFLICT (id) DO UPDATE
        SET offset_key = EXCLUDED.offset_key,
            offset_val = EXCLUDED.offset_val,
            record_insert_ts = EXCLUDED.record_insert_ts,
            record_insert_seq = EXCLUDED.record_insert_seq
        """;
    try (var connection =
            DriverManager.getConnection(
                PostgresFixture.jdbcUrl(fixture.postgres()),
                PostgresFixture.CDC_STATE_USER,
                PostgresFixture.CDC_STATE_PASSWORD);
        var statement = connection.prepareStatement(sql)) {
      statement.setString(1, offsetId);
      statement.setString(2, "01");
      statement.setString(3, "02");
      statement.setInt(4, 1);
      assertEquals(1, statement.executeUpdate());
      statement.setString(2, "03");
      statement.setString(3, "04");
      statement.setInt(4, 2);
      assertEquals(1, statement.executeUpdate());
    }
  }

  @Test
  void applicationRoleCannotMutateImmutableLifecycleEvents() throws SQLException {
    var payment = registerPaymentForTest();
    try (var connection =
        DriverManager.getConnection(
            PostgresFixture.jdbcUrl(fixture.postgres()),
            PostgresFixture.APP_USER,
            PostgresFixture.APP_PASSWORD)) {
      assertForbidden(
          connection,
          "UPDATE kra.payment_lifecycle_event SET event_type = ? WHERE payment_id = ?",
          PaymentLifecycleEventType.STATUS_CHANGED.name(),
          payment.paymentId());
      assertForbidden(
          connection,
          "DELETE FROM kra.payment_lifecycle_event WHERE payment_id = ?",
          null,
          payment.paymentId());
      assertForbidden(
          connection,
          "UPDATE kra.payment_request_lifecycle_event SET event_type = ? WHERE payment_request_id = ?",
          "FAILED",
          payment.paymentRequestId());
      assertForbidden(
          connection,
          "DELETE FROM kra.payment_request_lifecycle_event WHERE payment_request_id = ?",
          null,
          payment.paymentRequestId());
    }
  }

  private static void assertForbidden(
      java.sql.Connection connection, String sql, String eventType, UUID aggregateId)
      throws SQLException {
    try (var statement = connection.prepareStatement(sql)) {
      if (eventType == null) statement.setObject(1, aggregateId);
      else {
        statement.setString(1, eventType);
        statement.setObject(2, aggregateId);
      }
      assertThrows(SQLException.class, statement::executeUpdate);
    }
  }
}
