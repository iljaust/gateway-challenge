package com.checkout.payment.gateway.exception;

public class CardExpiredException extends RuntimeException {

  public CardExpiredException() {
    super("Card expired");
  }
}
