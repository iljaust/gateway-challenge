package com.checkout.payment.gateway.support;

import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.Map;

/**
 * The demo merchants of src/test/resources/config/application.yaml, which docker-compose.yml
 * configures with the same passwords.
 */
public final class TestMerchants {

  private static final Map<String, String> PASSWORDS = Map.of(
      "merchant-a", "merchant-a-demo-password",
      "merchant-b", "merchant-b-demo-password");

  private TestMerchants() {
  }

  public static String password(String merchantId) {
    return PASSWORDS.get(merchantId);
  }

  public static String basicAuth(String merchantId) {
    return basicAuth(merchantId, password(merchantId));
  }

  public static String basicAuth(String username, String password) {
    return "Basic " + Base64.getEncoder()
        .encodeToString((username + ":" + password).getBytes(StandardCharsets.UTF_8));
  }
}
