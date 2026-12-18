package com.checkout.payment.gateway.enums;

public enum DeclineReason {
  /** The issuer refused the payment. */
  ISSUER_DECLINED,
  /** The bank did not handle the payment: nothing is held. */
  BANK_UNAVAILABLE,
  /** The payment was sent but no usable answer came back: a hold may exist. */
  OUTCOME_UNKNOWN
}
