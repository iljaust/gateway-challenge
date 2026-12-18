package com.checkout.payment.gateway.model;

import java.util.Locale;

public record BankPaymentRequest(
    String cardNumber,
    String expiryDate,
    String currency,
    long amount,
    String cvv) {

  public static BankPaymentRequest from(PostPaymentRequest request) {
    return new BankPaymentRequest(
        request.cardNumber(),
        String.format(Locale.ROOT, "%02d/%04d", request.expiryMonth(), request.expiryYear()),
        request.currency(),
        request.amount(),
        request.cvv());
  }

  @Override
  public String toString() {
    return "BankPaymentRequest[cardNumber=" + CardNumbers.masked(cardNumber)
        + ", expiryDate=" + expiryDate + ", currency=" + currency + ", amount=" + amount
        + ", cvv=***]";
  }
}
