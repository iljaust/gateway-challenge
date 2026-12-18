package com.checkout.payment.gateway.client;

public record BankResult(Outcome outcome, String authorizationCode) {

  public enum Outcome {
    AUTHORIZED,
    DECLINED,
    UNAVAILABLE,
    TIMEOUT,
    NO_USABLE_ANSWER
  }

  public BankResult {
    if ((outcome == Outcome.AUTHORIZED) == (authorizationCode == null)) {
      throw new IllegalArgumentException("Only an authorization has an authorization code");
    }
  }

  public static BankResult authorized(String authorizationCode) {
    return new BankResult(Outcome.AUTHORIZED, authorizationCode);
  }

  public static BankResult of(Outcome outcome) {
    return new BankResult(outcome, null);
  }
}
