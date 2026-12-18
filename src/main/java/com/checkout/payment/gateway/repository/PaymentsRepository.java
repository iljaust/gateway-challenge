package com.checkout.payment.gateway.repository;

import com.checkout.payment.gateway.enums.DeclineReason;
import com.checkout.payment.gateway.enums.FailureDetail;
import com.checkout.payment.gateway.enums.PaymentStatus;
import com.checkout.payment.gateway.model.Payment;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/**
 * Each statement commits on its own: no transaction, and so no lock, is ever held while the bank
 * is being called.
 */
@Repository
public class PaymentsRepository {

  private final JdbcClient jdbc;

  public PaymentsRepository(JdbcClient jdbc) {
    this.jdbc = jdbc;
  }

  /** Returns false, inserting nothing, when the merchant has already used the idempotency key. */
  public boolean insertPending(Payment payment) {
    return jdbc.sql("""
            insert into payments (id, merchant_id, idempotency_key, status,
                card_last_four, expiry_month, expiry_year, currency, amount, created_at,
                updated_at)
            values (:id, :merchantId, :idempotencyKey, :status,
                :cardLastFour, :expiryMonth, :expiryYear, :currency, :amount, :createdAt,
                :updatedAt)
            on conflict (merchant_id, idempotency_key) do nothing
            returning id
            """)
        .param("id", payment.id())
        .param("merchantId", payment.merchantId())
        .param("idempotencyKey", payment.idempotencyKey())
        .param("status", PaymentStatus.PENDING.name())
        .param("cardLastFour", payment.cardLastFour())
        .param("expiryMonth", payment.expiryMonth())
        .param("expiryYear", payment.expiryYear())
        .param("currency", payment.currency())
        .param("amount", payment.amount())
        .param("createdAt", utc(payment.createdAt()))
        .param("updatedAt", utc(payment.updatedAt()))
        .query(UUID.class)
        .optional()
        .isPresent();
  }

  public Optional<Payment> findForMerchant(UUID id, String merchantId) {
    return jdbc.sql("select * from payments where id = :id and merchant_id = :merchantId")
        .param("id", id)
        .param("merchantId", merchantId)
        .query(PaymentsRepository::toPayment)
        .optional();
  }

  public Optional<Payment> findByIdempotencyKey(String merchantId, String idempotencyKey) {
    return jdbc.sql("""
            select * from payments
            where merchant_id = :merchantId and idempotency_key = :idempotencyKey
            """)
        .param("merchantId", merchantId)
        .param("idempotencyKey", idempotencyKey)
        .query(PaymentsRepository::toPayment)
        .optional();
  }

  /** Stores the outcome of a payment that was pending. */
  public void complete(Payment payment) {
    jdbc.sql("""
            update payments
            set status = :status, decline_reason = :declineReason,
                failure_detail = :failureDetail, authorization_code = :authorizationCode,
                updated_at = :updatedAt
            where id = :id
            """)
        .param("status", payment.status().name())
        .param("declineReason", nameOrNull(payment.declineReason()))
        .param("failureDetail", nameOrNull(payment.failureDetail()))
        .param("authorizationCode", payment.authorizationCode())
        .param("updatedAt", utc(payment.updatedAt()))
        .param("id", payment.id())
        .update();
  }

  private static Payment toPayment(ResultSet row, int rowNumber) throws SQLException {
    return new Payment(
        row.getObject("id", UUID.class),
        row.getString("merchant_id"),
        row.getString("idempotency_key"),
        PaymentStatus.valueOf(row.getString("status")),
        enumOrNull(DeclineReason.class, row.getString("decline_reason")),
        enumOrNull(FailureDetail.class, row.getString("failure_detail")),
        row.getString("authorization_code"),
        row.getString("card_last_four"),
        row.getInt("expiry_month"),
        row.getInt("expiry_year"),
        row.getString("currency"),
        row.getLong("amount"),
        row.getObject("created_at", OffsetDateTime.class).toInstant(),
        row.getObject("updated_at", OffsetDateTime.class).toInstant());
  }

  private static <E extends Enum<E>> E enumOrNull(Class<E> type, String name) {
    return name == null ? null : Enum.valueOf(type, name);
  }

  private static String nameOrNull(Enum<?> value) {
    return value == null ? null : value.name();
  }

  private static OffsetDateTime utc(Instant instant) {
    return instant.atOffset(ZoneOffset.UTC);
  }
}
