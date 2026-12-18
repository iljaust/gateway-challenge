package com.checkout.payment.gateway.model;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.Locale;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

class BankPaymentRequestTest {

  private final Locale originalFormatLocale = Locale.getDefault(Locale.Category.FORMAT);

  @AfterEach
  void restoreLocale() {
    Locale.setDefault(Locale.Category.FORMAT, originalFormatLocale);
  }

  @Test
  void expiryDateUsesAsciiDigitsWhateverTheDefaultLocale() {
    Locale.setDefault(Locale.Category.FORMAT, Locale.forLanguageTag("ar-EG"));

    BankPaymentRequest bankRequest = BankPaymentRequest.from(
        new PostPaymentRequest("2222405343248877", 4, 2027, "GBP", 100L, "123"));

    assertThat(bankRequest.expiryDate()).isEqualTo("04/2027");
  }
}
