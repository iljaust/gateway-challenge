package com.checkout.payment.gateway.client;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.okJson;
import static com.github.tomakehurst.wiremock.client.WireMock.post;
import static com.github.tomakehurst.wiremock.core.WireMockConfiguration.options;
import static org.assertj.core.api.Assertions.assertThat;

import com.checkout.payment.gateway.client.BankResult.Outcome;
import com.checkout.payment.gateway.model.BankPaymentRequest;
import com.github.tomakehurst.wiremock.WireMockServer;
import com.github.tomakehurst.wiremock.http.Fault;
import java.io.IOException;
import java.net.ServerSocket;
import java.net.http.HttpConnectTimeoutException;
import java.time.Duration;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.http.converter.json.JacksonJsonHttpMessageConverter;
import org.springframework.web.client.RestClient;
import tools.jackson.databind.PropertyNamingStrategies;
import tools.jackson.databind.json.JsonMapper;

/** How each way the bank can answer, or fail to, becomes a result. */
class HttpBankClientOutcomeTest {

  private final WireMockServer bank = new WireMockServer(options().dynamicPort());

  @BeforeEach
  void startBank() {
    bank.start();
  }

  @AfterEach
  void stopBank() {
    bank.stop();
  }

  @Test
  void approvalWithAUuidCodeIsAnAuthorization() {
    bank.stubFor(post("/payments").willReturn(okJson("""
        {"authorized": true, "authorization_code": "0bb07405-6d44-4b50-a8f4-2b1d2a3c4e5f"}
        """)));

    assertThat(client(bank.baseUrl()).authorize(request()))
        .isEqualTo(BankResult.authorized("0bb07405-6d44-4b50-a8f4-2b1d2a3c4e5f"));
  }

  @Test
  void issuerDeclineIsADecline() {
    bank.stubFor(post("/payments").willReturn(okJson("""
        {"authorized": false, "authorization_code": ""}
        """)));

    assertThat(client(bank.baseUrl()).authorize(request()))
        .isEqualTo(BankResult.of(Outcome.DECLINED));
  }

  @Test
  void bankAnsweringServiceUnavailableIsUnavailable() {
    bank.stubFor(post("/payments").willReturn(aResponse().withStatus(503)));

    assertThat(client(bank.baseUrl()).authorize(request()))
        .isEqualTo(BankResult.of(Outcome.UNAVAILABLE));
  }

  @Test
  void bankRefusingTheConnectionIsUnavailable() throws IOException {
    assertThat(client("http://localhost:" + closedPort()).authorize(request()))
        .isEqualTo(BankResult.of(Outcome.UNAVAILABLE));
  }

  @Test
  void connectionThatCannotBeOpenedInTimeIsUnavailable() {
    // A real connect timeout needs an address that silently drops packets, which no test
    // environment reliably has; the exception the JDK client raises for one stands in for it.
    RestClient.Builder connectTimesOut = RestClient.builder()
        .requestInterceptor((request, body, execution) -> {
          throw new HttpConnectTimeoutException("HTTP connect timed out");
        });
    BankClient client = new HttpBankClient(connectTimesOut,
        new BankProperties(bank.baseUrl(), Duration.ofSeconds(1), Duration.ofMillis(500)));

    assertThat(client.authorize(request())).isEqualTo(BankResult.of(Outcome.UNAVAILABLE));
  }

  @Test
  void bankThatDoesNotAnswerWithinTheReadTimeoutHasAnUnknownOutcome() {
    bank.stubFor(post("/payments").willReturn(okJson("""
        {"authorized": true, "authorization_code": "0bb07405-6d44-4b50-a8f4-2b1d2a3c4e5f"}
        """).withFixedDelay(2_000)));

    assertThat(client(bank.baseUrl()).authorize(request()))
        .isEqualTo(BankResult.of(Outcome.TIMEOUT));
  }

  @ParameterizedTest
  @EnumSource(value = Fault.class, names = {"CONNECTION_RESET_BY_PEER", "EMPTY_RESPONSE"})
  void connectionLostAfterSendingHasAnUnknownOutcome(Fault fault) {
    bank.stubFor(post("/payments").willReturn(aResponse().withFault(fault)));

    assertThat(client(bank.baseUrl()).authorize(request()))
        .isEqualTo(BankResult.of(Outcome.NO_USABLE_ANSWER));
  }

  @ParameterizedTest
  @ValueSource(ints = {400, 500, 502, 504})
  void unexpectedBankStatusHasAnUnknownOutcome(int status) {
    bank.stubFor(post("/payments").willReturn(aResponse().withStatus(status)));

    assertThat(client(bank.baseUrl()).authorize(request()))
        .isEqualTo(BankResult.of(Outcome.NO_USABLE_ANSWER));
  }

  @ParameterizedTest
  @ValueSource(strings = {
      "{\"authorized\": true}",
      "{\"authorized\": true, \"authorization_code\": null}",
      "{\"authorized\": true, \"authorization_code\": \"  \"}",
      "{\"authorized\": true, \"authorization_code\": \"2222405343248877\"}",
      "{\"authorized\": true, \"authorization_code\": "
          + "\"0bb07405-6d44-4b50-a8f4-2b1d2a3c4e5f\\u0000\"}",
      "{\"authorized\": true, \"authorization_code\": \"0bb07405\"}",
      "{\"authorization_code\": \"0bb07405-6d44-4b50-a8f4-2b1d2a3c4e5f\"}",
      "{\"authorized\": \"yes\"}",
      "not json"})
  void answerThatIsNeitherAnAuthorizationNorADeclineHasAnUnknownOutcome(String answer) {
    bank.stubFor(post("/payments").willReturn(okJson(answer)));

    assertThat(client(bank.baseUrl()).authorize(request()))
        .isEqualTo(BankResult.of(Outcome.NO_USABLE_ANSWER));
  }

  @Test
  void answerWithAMalformedContentTypeHasAnUnknownOutcome() {
    bank.stubFor(post("/payments").willReturn(aResponse()
        .withStatus(200)
        .withHeader("Content-Type", "invalid")
        .withBody("""
            {"authorized": true, "authorization_code": "0bb07405-6d44-4b50-a8f4-2b1d2a3c4e5f"}
            """)));

    assertThat(client(bank.baseUrl()).authorize(request()))
        .isEqualTo(BankResult.of(Outcome.NO_USABLE_ANSWER));
  }

  private static BankClient client(String baseUrl) {
    return new HttpBankClient(RestClient.builder().configureMessageConverters(converters ->
            converters.withJsonConverter(new JacksonJsonHttpMessageConverter(JsonMapper.builder()
                .propertyNamingStrategy(PropertyNamingStrategies.SNAKE_CASE)
                .build()))),
        new BankProperties(baseUrl, Duration.ofSeconds(1), Duration.ofMillis(500)));
  }

  private static BankPaymentRequest request() {
    return new BankPaymentRequest("2222405343248877", "04/2027", "GBP", 100L, "123");
  }

  /** A port that was free a moment ago: nothing listens on it, so connecting is refused. */
  private static int closedPort() throws IOException {
    try (ServerSocket socket = new ServerSocket(0)) {
      return socket.getLocalPort();
    }
  }
}
