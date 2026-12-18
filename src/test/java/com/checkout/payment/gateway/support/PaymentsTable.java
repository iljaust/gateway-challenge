package com.checkout.payment.gateway.support;

import java.sql.Timestamp;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;

/**
 * Reads the payments table with plain SQL, so a test sees what was stored rather than what the
 * repository under test makes of it. Timestamps are returned as {@link java.time.Instant}.
 */
public class PaymentsTable {

  private final JdbcClient jdbc;

  public PaymentsTable(JdbcClient jdbc) {
    this.jdbc = jdbc;
  }

  public Map<String, Object> row(UUID id) {
    Map<String, Object> row = jdbc.sql("select * from payments where id = :id")
        .param("id", id)
        .query()
        .singleRow();
    return withInstants(row);
  }

  public List<Map<String, Object>> rowsWithKey(String merchantId, String idempotencyKey) {
    return jdbc.sql("""
            select * from payments
            where merchant_id = :merchantId and idempotency_key = :idempotencyKey
            """)
        .param("merchantId", merchantId)
        .param("idempotencyKey", idempotencyKey)
        .query()
        .listOfRows()
        .stream()
        .map(PaymentsTable::withInstants)
        .toList();
  }

  /** The database is shared by every integration test: compare counts, never absolute values. */
  public long count() {
    return jdbc.sql("select count(*) from payments").query(Long.class).single();
  }

  private static Map<String, Object> withInstants(Map<String, Object> row) {
    row.replaceAll((column, value) -> value instanceof Timestamp t ? t.toInstant() : value);
    return row;
  }
}
