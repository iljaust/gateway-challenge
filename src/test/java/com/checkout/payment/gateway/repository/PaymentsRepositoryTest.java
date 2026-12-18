package com.checkout.payment.gateway.repository;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.checkout.payment.gateway.enums.DeclineReason;
import com.checkout.payment.gateway.enums.FailureDetail;
import com.checkout.payment.gateway.model.Payment;
import com.checkout.payment.gateway.model.PostPaymentRequest;
import com.checkout.payment.gateway.support.IntegrationTest;
import com.checkout.payment.gateway.support.PaymentsTable;
import java.time.Instant;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.simple.JdbcClient;

@IntegrationTest
class PaymentsRepositoryTest {

  private static final Instant CREATED_AT = Instant.parse("2026-12-17T10:15:30.123456Z");
  private static final Instant LATER = Instant.parse("2026-12-17T10:15:31.5Z");

  @Autowired
  private PaymentsRepository repository;

  @Autowired
  private JdbcClient jdbc;

  @Autowired
  private PaymentsTable payments;

  @Test
  void pendingPaymentIsStoredWithTheCardsLastFourDigitsAndNoOutcome() {
    Payment payment = pendingPayment("merchant-a", "key-1");

    repository.insertPending(payment);

    assertThat(payments.row(payment.id()))
        .containsEntry("merchant_id", "merchant-a")
        .containsEntry("idempotency_key", payment.idempotencyKey())
        .containsEntry("status", "PENDING")
        .containsEntry("decline_reason", null)
        .containsEntry("failure_detail", null)
        .containsEntry("authorization_code", null)
        .containsEntry("card_last_four", "0123")
        .containsEntry("expiry_month", 4)
        .containsEntry("expiry_year", 2027)
        .containsEntry("currency", "GBP")
        .containsEntry("amount", 1050L)
        .containsEntry("created_at", CREATED_AT)
        .containsEntry("updated_at", CREATED_AT);
  }

  @Test
  void pendingPaymentIsReadBackByItsMerchant() {
    Payment payment = pendingPayment("merchant-a", "key-1");

    assertThat(repository.insertPending(payment)).isTrue();

    assertThat(repository.findForMerchant(payment.id(), "merchant-a")).contains(payment);
  }

  @Test
  void keyAlreadyUsedByTheMerchantIsNotInsertedAgain() {
    String key = UUID.randomUUID().toString();
    Payment original = pendingPaymentWithKey("merchant-a", key);
    Payment duplicate = pendingPaymentWithKey("merchant-a", key);
    repository.insertPending(original);

    assertThat(repository.insertPending(duplicate)).isFalse();

    assertThat(payments.rowsWithKey("merchant-a", key)).singleElement()
        .satisfies(row -> assertThat(row).containsEntry("id", original.id()));
  }

  @Test
  void paymentIsFoundByTheIdempotencyKeyOfItsMerchant() {
    String key = UUID.randomUUID().toString();
    Payment payment = pendingPaymentWithKey("merchant-a", key);
    repository.insertPending(payment);

    assertThat(repository.findByIdempotencyKey("merchant-a", key)).contains(payment);
    assertThat(repository.findByIdempotencyKey("merchant-b", key)).isEmpty();
  }

  @Test
  void theSameKeyUsedByTwoMerchantsKeepsTwoPayments() {
    String key = UUID.randomUUID().toString();
    Payment ofMerchantA = pendingPaymentWithKey("merchant-a", key);
    Payment ofMerchantB = pendingPaymentWithKey("merchant-b", key);

    assertThat(repository.insertPending(ofMerchantA)).isTrue();
    assertThat(repository.insertPending(ofMerchantB)).isTrue();

    assertThat(repository.findByIdempotencyKey("merchant-a", key)).contains(ofMerchantA);
    assertThat(repository.findByIdempotencyKey("merchant-b", key)).contains(ofMerchantB);
  }

  @Test
  void paymentIsNotFoundForAnotherMerchant() {
    Payment payment = pendingPayment("merchant-a", "key-1");
    repository.insertPending(payment);

    assertThat(repository.findForMerchant(payment.id(), "merchant-b")).isEmpty();
  }

  @Test
  void authorizingAPendingPaymentRecordsTheAuthorizationCode() {
    Payment payment = pendingPayment("merchant-a", "key-1");
    repository.insertPending(payment);

    repository.complete(payment.authorized("0bb07405-6d44-4b50-a8f4-2b1d2a3c4e5f", LATER));

    assertThat(payments.row(payment.id()))
        .containsEntry("status", "AUTHORIZED")
        .containsEntry("decline_reason", null)
        .containsEntry("failure_detail", null)
        .containsEntry("authorization_code", "0bb07405-6d44-4b50-a8f4-2b1d2a3c4e5f")
        .containsEntry("updated_at", LATER)
        .containsEntry("created_at", CREATED_AT);
  }

  @Test
  void decliningAPendingPaymentRecordsWhyAndWhatCausedIt() {
    Payment payment = pendingPayment("merchant-a", "key-1");
    repository.insertPending(payment);

    repository.complete(
        payment.declined(DeclineReason.OUTCOME_UNKNOWN, FailureDetail.BANK_TIMEOUT, LATER));

    assertThat(payments.row(payment.id()))
        .containsEntry("status", "DECLINED")
        .containsEntry("decline_reason", "OUTCOME_UNKNOWN")
        .containsEntry("failure_detail", "BANK_TIMEOUT")
        .containsEntry("authorization_code", null)
        .containsEntry("updated_at", LATER)
        .containsEntry("created_at", CREATED_AT);
  }

  @Test
  void paymentWithoutAnUnknownOutcomeCannotCarryAFailureDetail() {
    Payment payment = pendingPayment("merchant-a", "key-1");
    repository.insertPending(payment);

    assertThatThrownBy(() -> jdbc.sql("update payments set failure_detail = 'BANK_TIMEOUT' "
            + "where id = :id")
        .param("id", payment.id())
        .update())
        .isInstanceOf(DataIntegrityViolationException.class);
  }

  /** Fresh key per call: the database is shared by every integration test. */
  private static Payment pendingPayment(String merchantId, String keyPrefix) {
    return pendingPaymentWithKey(merchantId, keyPrefix + "-" + UUID.randomUUID());
  }

  private static Payment pendingPaymentWithKey(String merchantId, String key) {
    return Payment.pending(UUID.randomUUID(), merchantId, key,
        new PostPaymentRequest("4111110000000123", 4, 2027, "GBP", 1050L, "987"), CREATED_AT);
  }
}
