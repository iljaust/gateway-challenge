package com.checkout.payment.gateway.client;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.anyRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.anyUrl;
import static com.github.tomakehurst.wiremock.client.WireMock.okJson;
import static com.github.tomakehurst.wiremock.client.WireMock.post;
import static com.github.tomakehurst.wiremock.client.WireMock.temporaryRedirect;
import static com.github.tomakehurst.wiremock.core.WireMockConfiguration.options;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowable;

import com.checkout.payment.gateway.model.BankPaymentRequest;
import com.github.tomakehurst.wiremock.WireMockServer;
import java.time.Duration;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.web.client.RestClient;

class HttpBankClientCardDataLeakTest {

  private static final String CARD_NUMBER = "2222405343248877";
  private static final String CVV = "987";

  private final WireMockServer bank = new WireMockServer(options().dynamicPort());
  private final WireMockServer elsewhere = new WireMockServer(options().dynamicPort());

  @BeforeEach
  void startServers() {
    bank.start();
    elsewhere.start();
  }

  @AfterEach
  void stopServers() {
    bank.stop();
    elsewhere.stop();
  }

  @Test
  void bankRedirectIsNotFollowed() {
    bank.stubFor(post("/payments")
        .willReturn(temporaryRedirect(elsewhere.baseUrl() + "/payments")));
    elsewhere.stubFor(post("/payments").willReturn(okJson("""
        {"authorized": true, "authorization_code": "0bb07405-6d44-4b50-a8f4-2b1d2a3c4e5f"}
        """)));

    catchThrowable(() -> client().authorize(request()));

    elsewhere.verify(0, anyRequestedFor(anyUrl()));
  }

  @Test
  void bankErrorEchoingTheCardIsNotCarriedInTheResult() {
    bank.stubFor(post("/payments").willReturn(aResponse().withStatus(400)
        .withHeader("Content-Type", "application/json")
        .withBody("""
            {"error": "bad request", "card_number": "%s", "cvv": "%s"}
            """.formatted(CARD_NUMBER, CVV))));

    assertThat(client().authorize(request()))
        .isEqualTo(BankResult.of(BankResult.Outcome.NO_USABLE_ANSWER));
  }

  @Test
  void unreadableBankAnswerEchoingTheCardIsNotCarriedInTheResult() {
    bank.stubFor(post("/payments").willReturn(okJson("""
        {"authorized": "%s", "authorization_code": "%s"}
        """.formatted(CARD_NUMBER, CVV))));

    assertThat(client().authorize(request()))
        .isEqualTo(BankResult.of(BankResult.Outcome.NO_USABLE_ANSWER));
  }

  private BankClient client() {
    return new HttpBankClient(RestClient.builder(),
        new BankProperties(bank.baseUrl(), Duration.ofSeconds(1), Duration.ofSeconds(1)));
  }

  private static BankPaymentRequest request() {
    return new BankPaymentRequest(CARD_NUMBER, "04/2027", "GBP", 100L, CVV);
  }
}
