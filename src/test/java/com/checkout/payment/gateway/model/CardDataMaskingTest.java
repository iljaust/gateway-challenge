package com.checkout.payment.gateway.model;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

class CardDataMaskingTest {

  private static final String CARD_NUMBER = "4111110000000123";
  private static final String CVV = "987";
  private static final PostPaymentRequest REQUEST =
      new PostPaymentRequest(CARD_NUMBER, 4, 2027, "GBP", 1050L, CVV);

  @Test
  void paymentRequestPrintsNeitherCardNumberNorCvv() {
    assertThat(REQUEST.toString())
        .doesNotContain(CARD_NUMBER)
        .doesNotContain(CVV)
        .contains("0123");
  }

  @Test
  void bankRequestPrintsNeitherCardNumberNorCvv() {
    assertThat(BankPaymentRequest.from(REQUEST).toString())
        .doesNotContain(CARD_NUMBER)
        .doesNotContain(CVV)
        .contains("0123");
  }
}
