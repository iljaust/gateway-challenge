package com.checkout.payment.gateway.model;

import com.checkout.payment.gateway.validation.SupportedCurrency;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Positive;
import java.time.YearMonth;

/**
 * Amount is in minor currency units. Validation messages never quote the submitted value. Expiry
 * depends on the clock, so the service checks it before it reserves or replays the idempotency
 * key: even an exact retry is rejected once the card's expiry month has passed.
 */
public record PostPaymentRequest(
    @NotNull(message = "is required")
    @Pattern(regexp = "^[0-9]{14,19}$",
        message = "must be 14 to 19 digits, with no other characters")
    String cardNumber,
    @NotNull(message = "is required")
    @Min(value = FIRST_MONTH, message = "must be between 1 and 12")
    @Max(value = LAST_MONTH, message = "must be between 1 and 12")
    Integer expiryMonth,
    @NotNull(message = "is required")
    @Min(value = MIN_YEAR, message = "must be a four-digit year")
    @Max(value = MAX_YEAR, message = "must be a four-digit year")
    Integer expiryYear,
    @NotNull(message = "is required")
    @SupportedCurrency
    String currency,
    @NotNull(message = "is required")
    @Positive(message = "must be greater than zero, in minor currency units")
    Long amount,
    @NotNull(message = "is required")
    @Pattern(regexp = "^[0-9]{3,4}$", message = "must be 3 or 4 digits")
    String cvv) {

  public static final int FIRST_MONTH = 1;
  public static final int LAST_MONTH = 12;
  public static final int MIN_YEAR = 1000;
  public static final int MAX_YEAR = 9999;

  /** A card is usable through the end of its expiry month. Only for a request that is valid. */
  public boolean cardExpiredBefore(YearMonth month) {
    return YearMonth.of(expiryYear, expiryMonth).isBefore(month);
  }

  @Override
  public String toString() {
    return "PostPaymentRequest[cardNumber=" + CardNumbers.masked(cardNumber)
        + ", expiryMonth=" + expiryMonth + ", expiryYear=" + expiryYear
        + ", currency=" + currency + ", amount=" + amount + ", cvv=***]";
  }
}
