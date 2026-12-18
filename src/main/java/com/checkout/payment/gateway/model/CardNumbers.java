package com.checkout.payment.gateway.model;

/** The only forms of a card number allowed to leave the request: its last four digits. */
public final class CardNumbers {

  private CardNumbers() {
  }

  /** Kept as text so leading zeros survive ("0123", never "123"). */
  public static String lastFour(String cardNumber) {
    return cardNumber.substring(cardNumber.length() - 4);
  }

  /** For {@code toString()}: never throws, whatever was submitted. */
  static String masked(String cardNumber) {
    return cardNumber == null || cardNumber.length() < 4 ? "****" : "****" + lastFour(cardNumber);
  }
}
