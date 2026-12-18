package com.checkout.payment.gateway;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.matching;
import static com.github.tomakehurst.wiremock.client.WireMock.matchingJsonPath;
import static com.github.tomakehurst.wiremock.client.WireMock.okJson;
import static com.github.tomakehurst.wiremock.client.WireMock.post;
import static org.assertj.core.api.Assertions.assertThat;

import com.checkout.payment.gateway.support.FixedClockConfiguration;
import com.checkout.payment.gateway.support.PostgresContainerConfiguration;
import com.checkout.payment.gateway.support.TestMerchants;
import com.github.tomakehurst.wiremock.WireMockServer;
import com.github.tomakehurst.wiremock.matching.StringValuePattern;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpRequest.BodyPublishers;
import java.net.http.HttpResponse;
import java.net.http.HttpResponse.BodyHandlers;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.SpringBootTest.WebEnvironment;
import org.springframework.boot.test.web.server.LocalManagementPort;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Import;
import org.wiremock.spring.ConfigureWireMock;
import org.wiremock.spring.EnableWireMock;
import org.wiremock.spring.InjectWireMock;

/**
 * What an operator reads from {@code /actuator/prometheus}: an issuer refusal, a bank outage and a
 * timeout are told apart by both the payment counter and the bank timer. The bank stub answers by
 * the card's last digit, as the simulator does.
 */
@Tag("integration")
@SpringBootTest(webEnvironment = WebEnvironment.RANDOM_PORT, properties = {
    "management.server.port=0",
    "gateway.bank.read-timeout=300ms"})
@Import({PostgresContainerConfiguration.class, FixedClockConfiguration.class})
@EnableWireMock(@ConfigureWireMock(name = "bank", baseUrlProperties = "gateway.bank.base-url"))
class PaymentMetricsExportTest {

  private static final String ISSUER_DECLINED_PAYMENTS =
      "payments_total{currency=\"GBP\",decline_reason=\"issuer_declined\",status=\"declined\"}";
  private static final String BANK_UNAVAILABLE_PAYMENTS =
      "payments_total{currency=\"GBP\",decline_reason=\"bank_unavailable\",status=\"declined\"}";
  private static final String OUTCOME_UNKNOWN_PAYMENTS =
      "payments_total{currency=\"GBP\",decline_reason=\"outcome_unknown\",status=\"declined\"}";
  private static final String BANK_DECLINED = "bank_requests_seconds_count{outcome=\"declined\"}";
  private static final String BANK_UNAVAILABLE =
      "bank_requests_seconds_count{outcome=\"unavailable\"}";
  private static final String BANK_TIMEOUT = "bank_requests_seconds_count{outcome=\"timeout\"}";

  private final HttpClient http = HttpClient.newHttpClient();

  @LocalServerPort
  private int apiPort;
  @LocalManagementPort
  private int managementPort;
  @InjectWireMock("bank")
  private WireMockServer bank;

  @BeforeEach
  void stubTheBankByLastDigit() {
    bank.stubFor(post("/payments")
        .withRequestBody(matchingJsonPath("$.card_number", matchingLastDigit("[2468]")))
        .willReturn(okJson("{\"authorized\": false, \"authorization_code\": \"\"}")));
    bank.stubFor(post("/payments")
        .withRequestBody(matchingJsonPath("$.card_number", matchingLastDigit("0")))
        .willReturn(aResponse().withStatus(503)));
    bank.stubFor(post("/payments")
        .withRequestBody(matchingJsonPath("$.card_number", matchingLastDigit("9")))
        .willReturn(okJson("""
            {"authorized": true, "authorization_code": "0bb07405-6d44-4b50-a8f4-2b1d2a3c4e5f"}
            """)
            .withFixedDelay(1_000)));
  }

  @Test
  void issuerRefusalBankOutageAndTimeoutAreDistinctSeries() throws Exception {
    String before = scrape();

    postPayment(UUID.randomUUID().toString(), "2222405343248878");
    postPayment(UUID.randomUUID().toString(), "2222405343248870");
    postPayment(UUID.randomUUID().toString(), "2222405343248879");

    String after = scrape();
    assertThat(increase(before, after, ISSUER_DECLINED_PAYMENTS)).isEqualTo(1);
    assertThat(increase(before, after, BANK_UNAVAILABLE_PAYMENTS)).isEqualTo(1);
    assertThat(increase(before, after, OUTCOME_UNKNOWN_PAYMENTS)).isEqualTo(1);
    assertThat(increase(before, after, BANK_DECLINED)).isEqualTo(1);
    assertThat(increase(before, after, BANK_UNAVAILABLE)).isEqualTo(1);
    assertThat(increase(before, after, BANK_TIMEOUT)).isEqualTo(1);
  }

  @Test
  void replayAndRetrievalAddNoPaymentAndNoBankRequest() throws Exception {
    String key = UUID.randomUUID().toString();
    HttpResponse<String> created = postPayment(key, "2222405343248878");
    String before = scrape();

    assertThat(postPayment(key, "2222405343248878").headers().firstValue("Idempotent-Replayed"))
        .contains("true");
    String location = created.headers().firstValue("Location").orElseThrow();
    assertThat(send(HttpRequest.newBuilder(URI.create("http://localhost:" + apiPort + location))
        .header("Authorization", TestMerchants.basicAuth("merchant-a"))).statusCode())
        .isEqualTo(200);

    String after = scrape();
    assertThat(increase(before, after, ISSUER_DECLINED_PAYMENTS)).isZero();
    assertThat(increase(before, after, BANK_DECLINED)).isZero();
  }

  private static StringValuePattern matchingLastDigit(String digits) {
    return matching(".*" + digits);
  }

  private HttpResponse<String> postPayment(String key, String cardNumber) throws Exception {
    HttpResponse<String> response = send(HttpRequest.newBuilder(
            URI.create("http://localhost:" + apiPort + "/api/v1/payments"))
        .header("Authorization", TestMerchants.basicAuth("merchant-a"))
        .header("Idempotency-Key", key)
        .header("Content-Type", "application/json")
        .POST(BodyPublishers.ofString("""
            {"card_number": "%s", "expiry_month": 4, "expiry_year": 2027,
             "currency": "GBP", "amount": 1050, "cvv": "123"}
            """.formatted(cardNumber))));
    assertThat(response.statusCode()).as(response.body()).isEqualTo(201);
    return response;
  }

  private String scrape() throws Exception {
    return send(HttpRequest.newBuilder(
        URI.create("http://localhost:" + managementPort + "/actuator/prometheus"))).body();
  }

  private HttpResponse<String> send(HttpRequest.Builder request) throws Exception {
    return http.send(request.build(), BodyHandlers.ofString());
  }

  /** A series absent from a scrape has not happened yet: zero. */
  private static double increase(String before, String after, String series) {
    return value(after, series) - value(before, series);
  }

  private static double value(String scrape, String series) {
    return scrape.lines()
        .filter(line -> line.startsWith(series + " "))
        .mapToDouble(line -> Double.parseDouble(line.substring(series.length() + 1)))
        .findFirst()
        .orElse(0);
  }
}
