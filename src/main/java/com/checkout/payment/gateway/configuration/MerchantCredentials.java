package com.checkout.payment.gateway.configuration;

import java.util.Map;
import org.springframework.boot.context.properties.ConfigurationProperties;

/** Errors name the merchant, never the password. */
@ConfigurationProperties("gateway.security")
public record MerchantCredentials(Map<String, String> merchants) {

  /** The width of payments.merchant_id: a longer id would log in, then fail every insert. */
  private static final int MAX_MERCHANT_ID_LENGTH = 64;

  public MerchantCredentials {
    if (merchants == null || merchants.isEmpty()) {
      throw new IllegalArgumentException("gateway.security.merchants must name a merchant");
    }
    merchants.forEach((merchantId, password) -> {
      if (merchantId.length() > MAX_MERCHANT_ID_LENGTH) {
        throw new IllegalArgumentException("gateway.security.merchants." + merchantId
            + " is longer than " + MAX_MERCHANT_ID_LENGTH + " characters");
      }
      if (password == null || password.isBlank()) {
        throw new IllegalArgumentException(
            "gateway.security.merchants." + merchantId + " must not be blank");
      }
    });
    merchants = Map.copyOf(merchants);
  }

  @Override
  public String toString() {
    return "MerchantCredentials" + merchants.keySet();
  }
}
