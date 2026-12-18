package com.checkout.payment.gateway.enums;

public enum FailureDetail {
  /** The bank did not answer within the read timeout. */
  BANK_TIMEOUT,
  /** The connection was lost after sending, or the bank's answer could not be used. */
  BANK_NO_USABLE_ANSWER
}
