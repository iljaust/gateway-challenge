package com.checkout.payment.gateway.model;

import com.checkout.payment.gateway.exception.InvalidIdempotencyKeyException;
import java.util.regex.Pattern;

/**
 * Kept and compared exactly as sent. The comma is outside the alphabet because Spring joins a
 * repeated header's values with commas, which is how a key sent twice is refused.
 */
public record IdempotencyKey(String value) {

  public static final String HEADER = "Idempotency-Key";

  private static final Pattern FORMAT = Pattern.compile("[A-Za-z0-9._-]{1,255}");

  public IdempotencyKey {
    if (value == null || !FORMAT.matcher(value).matches()) {
      throw new InvalidIdempotencyKeyException("Send one " + HEADER
          + " header of 1 to 255 letters, digits, '.', '_' or '-'.");
    }
  }

  /**
   * Keys are stored verbatim, so a caller that reused the card number as its key would make the
   * gateway keep the full number. Only this exact mistake can be caught.
   */
  public IdempotencyKey notTheCardNumber(String cardNumber) {
    if (value.equals(cardNumber)) {
      throw new InvalidIdempotencyKeyException("The " + HEADER
          + " must not be the card number. Send an opaque identifier, such as a random UUID.");
    }
    return this;
  }
}
