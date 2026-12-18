package com.checkout.payment.gateway.validation;

import jakarta.validation.ConstraintValidator;
import jakarta.validation.ConstraintValidatorContext;
import java.util.List;

public class SupportedCurrencyValidator implements ConstraintValidator<SupportedCurrency, String> {

  /** The only place the accepted currencies are listed. */
  public static final List<String> CURRENCIES = List.of("USD", "GBP", "EUR");

  private static final String MESSAGE = "must be one of " + String.join(", ", CURRENCIES);

  @Override
  public boolean isValid(String currency, ConstraintValidatorContext context) {
    if (currency == null || CURRENCIES.contains(currency)) {
      return true;
    }
    context.disableDefaultConstraintViolation();
    context.buildConstraintViolationWithTemplate(MESSAGE).addConstraintViolation();
    return false;
  }
}
