package com.checkout.payment.gateway.support;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class CardDataAssertionsTest {

  private static final String CARD_NUMBER = "4111110000000123";
  private static final String CVV = "7319";

  @ParameterizedTest
  @ValueSource(strings = {
      "{\"trace.id\":\"aaaaaaaaaaaa7319bbbbbbbbbbbbbbbb\"}",
      "{\"span.id\":\"7319bbbbbbbbbbbb\"}",
      "Payment aaaaaaaa-7319-4bbb-8ccc-dddddddddddd authorized",
      "Started in 8.7319 seconds"})
  void randomIdsAndTimingsAreNotTakenForTheCvv(String output) {
    assertThatCode(() -> CardDataAssertions.assertNoCardData(output, CARD_NUMBER, CVV))
        .doesNotThrowAnyException();
  }

  @ParameterizedTest
  @ValueSource(strings = {"{\"cvv\":\"7319\"}", "cvv=7319", "card 4111110000000123"})
  void cardDataIsFound(String output) {
    assertThatThrownBy(() -> CardDataAssertions.assertNoCardData(output, CARD_NUMBER, CVV))
        .isInstanceOf(AssertionError.class);
  }
}
