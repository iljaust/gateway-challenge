package com.checkout.payment.gateway.exception;

public class PaymentInProgressException extends RuntimeException {

  public PaymentInProgressException() {
    super("Payment in progress");
  }
}
