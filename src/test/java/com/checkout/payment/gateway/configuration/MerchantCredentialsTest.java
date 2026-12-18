package com.checkout.payment.gateway.configuration;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;

import java.util.Map;
import org.junit.jupiter.api.Test;

class MerchantCredentialsTest {

  @Test
  void atLeastOneMerchantIsRequired() {
    assertThatIllegalArgumentException().isThrownBy(() -> new MerchantCredentials(Map.of()))
        .withMessageContaining("gateway.security.merchants");
    assertThatIllegalArgumentException().isThrownBy(() -> new MerchantCredentials(null))
        .withMessageContaining("gateway.security.merchants");
  }

  @Test
  void blankPasswordIsRefusedWithoutBeingQuoted() {
    assertThatIllegalArgumentException()
        .isThrownBy(() -> new MerchantCredentials(Map.of("merchant-a", "  ")))
        .withMessage("gateway.security.merchants.merchant-a must not be blank");
  }

  @Test
  void merchantIdMustFitThePaymentsTable() {
    String tooLong = "m".repeat(65);

    assertThatIllegalArgumentException()
        .isThrownBy(() -> new MerchantCredentials(Map.of(tooLong, "a-password")))
        .withMessage("gateway.security.merchants." + tooLong + " is longer than 64 characters");
    assertThat(new MerchantCredentials(Map.of("m".repeat(64), "a-password")).merchants())
        .hasSize(1);
  }

  @Test
  void textFormNamesTheMerchantsButNotTheirPasswords() {
    MerchantCredentials credentials = new MerchantCredentials(Map.of("merchant-a", "secret-a"));

    assertThat(credentials.toString()).contains("merchant-a").doesNotContain("secret-a");
  }
}
