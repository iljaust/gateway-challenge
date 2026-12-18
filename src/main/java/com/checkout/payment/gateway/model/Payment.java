package com.checkout.payment.gateway.model;

import com.checkout.payment.gateway.enums.DeclineReason;
import com.checkout.payment.gateway.enums.FailureDetail;
import com.checkout.payment.gateway.enums.PaymentStatus;
import java.time.Instant;
import java.util.UUID;

public record Payment(
    UUID id,
    String merchantId,
    String idempotencyKey,
    PaymentStatus status,
    DeclineReason declineReason,
    FailureDetail failureDetail,
    String authorizationCode,
    String cardLastFour,
    int expiryMonth,
    int expiryYear,
    String currency,
    long amount,
    Instant createdAt,
    Instant updatedAt) {

  /** Keeps only the card's last four digits and expiry from the request. */
  public static Payment pending(UUID id, String merchantId, String idempotencyKey,
      PostPaymentRequest request, Instant createdAt) {
    return new Payment(id, merchantId, idempotencyKey, PaymentStatus.PENDING, null, null, null,
        CardNumbers.lastFour(request.cardNumber()), request.expiryMonth(), request.expiryYear(),
        request.currency(), request.amount(), createdAt, createdAt);
  }

  public Payment authorized(String authorizationCode, Instant updatedAt) {
    return new Payment(id, merchantId, idempotencyKey, PaymentStatus.AUTHORIZED, null, null,
        authorizationCode, cardLastFour, expiryMonth, expiryYear, currency, amount, createdAt,
        updatedAt);
  }

  public Payment declined(DeclineReason reason, FailureDetail failureDetail, Instant updatedAt) {
    return new Payment(id, merchantId, idempotencyKey, PaymentStatus.DECLINED,
        reason, failureDetail, null, cardLastFour, expiryMonth, expiryYear, currency, amount,
        createdAt, updatedAt);
  }

  /**
   * Whether a request repeats the one that made this payment, by the fields stored with it. A
   * reused key with another card ending in the same four digits passes: telling them apart would
   * mean keeping more of the card number.
   */
  public boolean matches(PostPaymentRequest request) {
    return cardLastFour.equals(CardNumbers.lastFour(request.cardNumber()))
        && expiryMonth == request.expiryMonth()
        && expiryYear == request.expiryYear()
        && currency.equals(request.currency())
        && amount == request.amount();
  }
}
