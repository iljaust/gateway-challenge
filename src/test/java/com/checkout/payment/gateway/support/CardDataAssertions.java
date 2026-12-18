package com.checkout.payment.gateway.support;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.regex.Pattern;

public final class CardDataAssertions {

  private static final Pattern UUID =
      Pattern.compile("\\p{XDigit}{8}(-\\p{XDigit}{4}){3}-\\p{XDigit}{12}");

  private CardDataAssertions() {
  }

  /**
   * The CVV is matched as a whole word not preceded by a dot, and UUIDs are left out of its
   * scan, so random ids (trace ids, payment ids) and timings such as "8.987 seconds" are not
   * taken for it.
   */
  public static void assertNoCardData(String output, String cardNumber, String cvv) {
    assertThat(output).doesNotContain(cardNumber);
    assertThat(UUID.matcher(output).replaceAll(""))
        .doesNotContainPattern("(?<![\\w.])" + Pattern.quote(cvv) + "(?!\\w)");
  }
}
