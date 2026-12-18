package com.checkout.payment.gateway.service;

import com.checkout.payment.gateway.model.Payment;

/** A payment and whether it was made by an earlier request with the same idempotency key. */
public record ProcessedPayment(Payment payment, boolean replayed) {

  static ProcessedPayment created(Payment payment) {
    return new ProcessedPayment(payment, false);
  }

  static ProcessedPayment replayed(Payment payment) {
    return new ProcessedPayment(payment, true);
  }
}
