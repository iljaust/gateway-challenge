package com.checkout.payment.gateway.logging;

import java.util.UUID;
import org.slf4j.MDC;

/**
 * Set once known; cleared by {@link LogContextFilter} when the request ends. Trace and span ids
 * are set by tracing itself.
 */
public final class LogContext {

  static final String MERCHANT_ID = "merchant_id";
  static final String PAYMENT_ID = "payment_id";

  private LogContext() {
  }

  public static void merchantId(String merchantId) {
    MDC.put(MERCHANT_ID, merchantId);
  }

  public static void paymentId(UUID paymentId) {
    MDC.put(PAYMENT_ID, paymentId.toString());
  }

  static void clear() {
    MDC.remove(MERCHANT_ID);
    MDC.remove(PAYMENT_ID);
  }
}
