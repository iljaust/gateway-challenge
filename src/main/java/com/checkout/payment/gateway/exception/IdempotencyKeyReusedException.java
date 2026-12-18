package com.checkout.payment.gateway.exception;

public class IdempotencyKeyReusedException extends RuntimeException {

  public IdempotencyKeyReusedException() {
    super("Idempotency key already used with a different payment request");
  }
}
