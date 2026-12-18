package com.checkout.payment.gateway.client;

import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * Both timeouts must be positive: Spring's JDK request factory reads a zero read timeout as no
 * limit at all, and a bank call without a limit would hold its payment in flight indefinitely.
 */
@ConfigurationProperties("gateway.bank")
public record BankProperties(String baseUrl, Duration connectTimeout, Duration readTimeout) {

  public BankProperties {
    requirePositive("connect-timeout", connectTimeout);
    requirePositive("read-timeout", readTimeout);
  }

  private static void requirePositive(String name, Duration timeout) {
    if (timeout == null || timeout.isZero() || timeout.isNegative()) {
      throw new IllegalArgumentException(
          "gateway.bank." + name + " must be positive, was " + timeout);
    }
  }
}
