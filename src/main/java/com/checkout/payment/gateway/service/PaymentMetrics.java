package com.checkout.payment.gateway.service;

import com.checkout.payment.gateway.client.BankResult;
import com.checkout.payment.gateway.model.Payment;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import java.util.Locale;
import java.util.function.Supplier;

/**
 * The gateway's business metrics. None is tagged by merchant: merchants are unbounded, so
 * per-merchant views come from logs and the database.
 */
final class PaymentMetrics {

  private static final String NO_DECLINE_REASON = "none";

  private final MeterRegistry registry;

  PaymentMetrics(MeterRegistry registry) {
    this.registry = registry;
  }

  /** Asks the bank, timing the request by what came of it. */
  BankResult timeBankRequest(Supplier<BankResult> request) {
    Timer.Sample sample = Timer.start(registry);
    BankResult result = request.get();
    sample.stop(registry.timer("bank.requests", "outcome", tag(result.outcome())));
    return result;
  }

  /** Counts a payment once, when its outcome is stored. */
  void completed(Payment payment) {
    registry.counter("payments",
            "status", tag(payment.status()),
            "decline_reason",
            payment.declineReason() == null ? NO_DECLINE_REASON : tag(payment.declineReason()),
            "currency", payment.currency())
        .increment();
  }

  /** As the API spells them. */
  static String tag(Enum<?> value) {
    return value.name().toLowerCase(Locale.ROOT);
  }
}
