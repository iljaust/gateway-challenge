package com.checkout.payment.gateway.model;

import com.fasterxml.jackson.annotation.JsonValue;
import java.util.UUID;

/**
 * What a merchant sees of a payment: never the card number, the authorization code or the failure
 * detail.
 */
public record PaymentResponse(
    UUID id,
    Status status,
    DeclineReason declineReason,
    String cardNumberLastFour,
    int expiryMonth,
    int expiryYear,
    String currency,
    long amount) {

  public enum Status {
    AUTHORIZED("Authorized"),
    DECLINED("Declined");

    private final String value;

    Status(String value) {
      this.value = value;
    }

    @JsonValue
    public String value() {
      return value;
    }
  }

  public enum DeclineReason {
    ISSUER_DECLINED("issuer_declined"),
    BANK_UNAVAILABLE("bank_unavailable"),
    OUTCOME_UNKNOWN("outcome_unknown");

    private final String value;

    DeclineReason(String value) {
      this.value = value;
    }

    @JsonValue
    public String value() {
      return value;
    }
  }

  public static PaymentResponse from(Payment payment) {
    return new PaymentResponse(payment.id(), status(payment), declineReason(payment),
        payment.cardLastFour(), payment.expiryMonth(), payment.expiryYear(), payment.currency(),
        payment.amount());
  }

  private static Status status(Payment payment) {
    return switch (payment.status()) {
      case AUTHORIZED -> Status.AUTHORIZED;
      case DECLINED -> Status.DECLINED;
      case PENDING -> throw new IllegalStateException("An in-flight payment has no outcome yet");
    };
  }

  private static DeclineReason declineReason(Payment payment) {
    if (payment.declineReason() == null) {
      return null;
    }
    return switch (payment.declineReason()) {
      case ISSUER_DECLINED -> DeclineReason.ISSUER_DECLINED;
      case BANK_UNAVAILABLE -> DeclineReason.BANK_UNAVAILABLE;
      case OUTCOME_UNKNOWN -> DeclineReason.OUTCOME_UNKNOWN;
    };
  }
}
