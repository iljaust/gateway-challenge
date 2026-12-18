package com.checkout.payment.gateway;

import static com.checkout.payment.gateway.support.FixedClockConfiguration.NOW;
import static com.checkout.payment.gateway.support.TestMerchants.basicAuth;
import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.okJson;
import static com.github.tomakehurst.wiremock.client.WireMock.post;
import static com.github.tomakehurst.wiremock.client.WireMock.postRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.urlEqualTo;
import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.not;
import static org.junit.jupiter.params.provider.Arguments.arguments;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.checkout.payment.gateway.support.IntegrationTest;
import com.checkout.payment.gateway.support.PaymentsTable;
import com.github.tomakehurst.wiremock.WireMockServer;
import com.github.tomakehurst.wiremock.client.ResponseDefinitionBuilder;
import com.github.tomakehurst.wiremock.http.Fault;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders;
import org.wiremock.spring.InjectWireMock;

@IntegrationTest
@AutoConfigureMockMvc
class PaymentsApiTest {

  private static final String REQUEST_BODY = """
      {
        "card_number": "4111110000000123",
        "expiry_month": 4,
        "expiry_year": 2027,
        "currency": "GBP",
        "amount": 1050,
        "cvv": "012"
      }
      """;
  private static final String AUTHORIZATION_CODE = "0bb07405-6d44-4b50-a8f4-2b1d2a3c4e5f";

  @Autowired
  private MockMvc mvc;
  @Autowired
  private PaymentsTable payments;
  @InjectWireMock("bank")
  private WireMockServer bank;

  @Test
  void authorizedPaymentIsRetrievableOnlyByItsMerchant() throws Exception {
    stubAuthorizingBank();
    String key = UUID.randomUUID().toString();

    MvcResult created = postPayment("merchant-a", key, REQUEST_BODY)
        .andExpect(status().isCreated())
        .andExpect(jsonPath("$.status").value("Authorized"))
        .andReturn();
    String location = created.getResponse().getHeader(HttpHeaders.LOCATION);
    Map<String, Object> stored = payments.row(paymentId(location));
    assertThat(stored)
        .containsEntry("status", "AUTHORIZED")
        .containsEntry("decline_reason", null)
        .containsEntry("failure_detail", null)
        .containsEntry("authorization_code", AUTHORIZATION_CODE);
    assertStoredRequest(stored, "merchant-a", key);

    mvc.perform(get(location).header(HttpHeaders.AUTHORIZATION, basicAuth("merchant-a")))
        .andExpect(status().isOk())
        .andExpect(content().json(created.getResponse().getContentAsString(), true))
        .andExpect(jsonPath("$.card_number_last_four").value("0123"));

    mvc.perform(get(location).header(HttpHeaders.AUTHORIZATION, basicAuth("merchant-b")))
        .andExpect(status().isNotFound())
        .andExpect(jsonPath("$.title").value("Payment not found"));
  }

  @Test
  void retryWithTheSameKeyAndFieldsIsAReplayOfTheOriginalAndTheBankIsCalledOnce()
      throws Exception {
    stubAuthorizingBank();
    String key = UUID.randomUUID().toString();
    MvcResult original = postPayment("merchant-a", key, REQUEST_BODY)
        .andExpect(status().isCreated())
        .andExpect(header().doesNotExist("Idempotent-Replayed"))
        .andReturn();

    // Same values, laid out differently and with a field the gateway does not know.
    postPayment("merchant-a", key, """
        {"cvv":"012","amount":1050,"currency":"GBP","expiry_year":2027,
          "expiry_month":4,   "card_number":"4111110000000123", "reference": "order-17"}
        """)
        .andExpect(status().isCreated())
        .andExpect(header().string("Idempotent-Replayed", "true"))
        .andExpect(header().string(HttpHeaders.LOCATION,
            original.getResponse().getHeader(HttpHeaders.LOCATION)))
        .andExpect(content().json(original.getResponse().getContentAsString(), true));

    assertThat(payments.rowsWithKey("merchant-a", key)).singleElement()
        .satisfies(stored -> assertThat(stored)
            .containsEntry("id", paymentId(original.getResponse().getHeader(HttpHeaders.LOCATION)))
            .containsEntry("status", "AUTHORIZED"));
    bank.verify(1, postRequestedFor(urlEqualTo("/payments")));
  }

  @Test
  void keyReusedWithADifferentAmountIsUnprocessableAndTheBankIsCalledOnce() throws Exception {
    stubAuthorizingBank();
    String key = UUID.randomUUID().toString();
    postPayment("merchant-a", key, REQUEST_BODY).andExpect(status().isCreated());

    postPayment("merchant-a", key, REQUEST_BODY.replace("1050", "1051"))
        .andExpect(status().isUnprocessableContent())
        .andExpect(jsonPath("$.type").value("/problems/idempotency-key-reused"));

    assertThat(payments.rowsWithKey("merchant-a", key)).singleElement()
        .satisfies(stored -> assertThat(stored)
            .containsEntry("amount", 1050L)
            .containsEntry("status", "AUTHORIZED"));
    bank.verify(1, postRequestedFor(urlEqualTo("/payments")));
  }

  @Test
  void invalidRequestWithAUsedKeyIsRejectedRatherThanAReusedKey() throws Exception {
    stubAuthorizingBank();
    String key = UUID.randomUUID().toString();
    postPayment("merchant-a", key, REQUEST_BODY).andExpect(status().isCreated());

    postPayment("merchant-a", key, REQUEST_BODY.replace("\"GBP\"", "\"JPY\""))
        .andExpect(status().isUnprocessableContent())
        .andExpect(jsonPath("$.type").value("/problems/payment-rejected"))
        .andExpect(jsonPath("$.errors[0].field").value("currency"));

    assertThat(payments.rowsWithKey("merchant-a", key)).singleElement()
        .satisfies(stored -> assertThat(stored)
            .containsEntry("currency", "GBP")
            .containsEntry("status", "AUTHORIZED"));
    bank.verify(1, postRequestedFor(urlEqualTo("/payments")));
  }

  @Test
  void rejectedRequestNeverReachesTheBank() throws Exception {
    stubAuthorizingBank();
    String key = UUID.randomUUID().toString();

    postPayment("merchant-a", key, REQUEST_BODY.replace("1050", "0"))
        .andExpect(status().isUnprocessableContent())
        .andExpect(header().doesNotExist(HttpHeaders.LOCATION))
        .andExpect(jsonPath("$.errors[0].field").value("amount"));

    assertThat(payments.rowsWithKey("merchant-a", key)).isEmpty();
    bank.verify(0, postRequestedFor(urlEqualTo("/payments")));
  }

  @ParameterizedTest(name = "{0}")
  @MethodSource("badRequests")
  void badRequestNeverReachesTheBank(String description, String key, String body)
      throws Exception {
    stubAuthorizingBank();
    long storedBefore = payments.count();

    postPayment("merchant-a", key, body)
        .andExpect(status().isBadRequest())
        .andExpect(header().doesNotExist(HttpHeaders.LOCATION));

    assertThat(payments.count()).isEqualTo(storedBefore);
    bank.verify(0, postRequestedFor(urlEqualTo("/payments")));
  }

  static Stream<Arguments> badRequests() {
    return Stream.of(
        arguments("unreadable body", UUID.randomUUID().toString(), "{\"card_number\": "),
        arguments("no Idempotency-Key", null, REQUEST_BODY),
        arguments("Idempotency-Key with a space", "two words", REQUEST_BODY));
  }

  @Test
  void expiredCardWithoutAKeyIsRefusedForTheKeyBeforeTheBankIsCalled() throws Exception {
    stubAuthorizingBank();
    long storedBefore = payments.count();

    postPayment("merchant-a", null, REQUEST_BODY.replace("\"expiry_year\": 2027",
        "\"expiry_year\": 2025"))
        .andExpect(status().isBadRequest())
        .andExpect(jsonPath("$.type").value("/problems/invalid-idempotency-key"));

    assertThat(payments.count()).isEqualTo(storedBefore);
    bank.verify(0, postRequestedFor(urlEqualTo("/payments")));
  }

  @Test
  void sameKeyFromAnotherMerchantMakesASeparatePayment() throws Exception {
    stubAuthorizingBank();
    String key = UUID.randomUUID().toString();
    MvcResult ofMerchantA = postPayment("merchant-a", key, REQUEST_BODY)
        .andExpect(status().isCreated())
        .andReturn();

    MvcResult ofMerchantB = postPayment("merchant-b", key, REQUEST_BODY)
        .andExpect(status().isCreated())
        .andExpect(header().doesNotExist("Idempotent-Replayed"))
        .andExpect(header().string(HttpHeaders.LOCATION,
            not(ofMerchantA.getResponse().getHeader(HttpHeaders.LOCATION))))
        .andReturn();

    assertThat(payments.rowsWithKey("merchant-a", key)).singleElement()
        .satisfies(stored -> assertThat(stored).containsEntry("id",
            paymentId(ofMerchantA.getResponse().getHeader(HttpHeaders.LOCATION))));
    assertThat(payments.rowsWithKey("merchant-b", key)).singleElement()
        .satisfies(stored -> assertThat(stored).containsEntry("id",
            paymentId(ofMerchantB.getResponse().getHeader(HttpHeaders.LOCATION))));
    bank.verify(2, postRequestedFor(urlEqualTo("/payments")));
  }

  @Test
  void paymentWhoseAnswerCannotBeWrittenInTheAcceptedFormatIsRefusedBeforeTheBankIsCalled()
      throws Exception {
    String key = UUID.randomUUID().toString();

    postPayment("merchant-a", key, REQUEST_BODY, MediaType.TEXT_PLAIN_VALUE)
        .andExpect(status().isNotAcceptable());

    assertThat(payments.rowsWithKey("merchant-a", key)).isEmpty();
    bank.verify(0, postRequestedFor(urlEqualTo("/payments")));
  }

  @ParameterizedTest
  @ValueSource(strings = {MediaType.APPLICATION_JSON_VALUE, MediaType.ALL_VALUE,
      "text/plain;q=0.5, application/*"})
  void paymentIsCreatedForAnyAcceptHeaderThatAllowsJson(String accept) throws Exception {
    stubAuthorizingBank();

    postPayment("merchant-a", UUID.randomUUID().toString(), REQUEST_BODY, accept)
        .andExpect(status().isCreated())
        .andExpect(content().contentType(MediaType.APPLICATION_JSON));
  }

  @ParameterizedTest
  @ValueSource(strings = {MediaType.ALL_VALUE, "application/json, application/problem+json"})
  void rejectedPaymentIsStillAProblemDocument(String accept) throws Exception {
    postPayment("merchant-a", UUID.randomUUID().toString(),
        REQUEST_BODY.replace("\"GBP\"", "\"JPY\""), accept)
        .andExpect(status().isUnprocessableContent())
        .andExpect(content().contentType(MediaType.APPLICATION_PROBLEM_JSON));
  }

  @ParameterizedTest(name = "{1}")
  @MethodSource("bankFailures")
  void paymentTheBankDidNotAuthorizeReadsTheSameOnPostReplayAndGetWithOneBankCall(
      ResponseDefinitionBuilder bankAnswer, String expectedReason, String storedReason,
      String storedFailureDetail) throws Exception {
    bank.stubFor(post("/payments").willReturn(bankAnswer));
    String key = UUID.randomUUID().toString();

    MvcResult created = postPayment("merchant-a", key, REQUEST_BODY)
        .andExpect(status().isCreated())
        .andExpect(header().exists(HttpHeaders.LOCATION))
        .andExpect(jsonPath("$.status").value("Declined"))
        .andExpect(jsonPath("$.decline_reason").value(expectedReason))
        .andReturn();
    String location = created.getResponse().getHeader(HttpHeaders.LOCATION);
    String body = created.getResponse().getContentAsString();

    postPayment("merchant-a", key, REQUEST_BODY)
        .andExpect(status().isCreated())
        .andExpect(header().string("Idempotent-Replayed", "true"))
        .andExpect(header().string(HttpHeaders.LOCATION, location))
        .andExpect(content().json(body, true));

    mvc.perform(get(location).header(HttpHeaders.AUTHORIZATION, basicAuth("merchant-a")))
        .andExpect(status().isOk())
        .andExpect(content().json(body, true));

    Map<String, Object> stored = payments.row(paymentId(location));
    assertThat(stored)
        .containsEntry("status", "DECLINED")
        .containsEntry("decline_reason", storedReason)
        .containsEntry("failure_detail", storedFailureDetail)
        .containsEntry("authorization_code", null);
    assertStoredRequest(stored, "merchant-a", key);
    assertThat(payments.rowsWithKey("merchant-a", key)).hasSize(1);
    bank.verify(1, postRequestedFor(urlEqualTo("/payments")));
  }

  static Stream<Arguments> bankFailures() {
    return Stream.of(
        arguments(okJson("""
            {"authorized": false, "authorization_code": ""}
            """), "issuer_declined", "ISSUER_DECLINED", null),
        arguments(aResponse().withStatus(503), "bank_unavailable", "BANK_UNAVAILABLE", null),
        arguments(aResponse().withFault(Fault.CONNECTION_RESET_BY_PEER), "outcome_unknown",
            "OUTCOME_UNKNOWN", "BANK_NO_USABLE_ANSWER"),
        arguments(aResponse()
            .withHeader("Content-Type", "invalid")
            .withBody("""
                {"authorized": true, "authorization_code": "0bb07405-6d44-4b50-a8f4-2b1d2a3c4e5f"}
                """),
            "outcome_unknown", "OUTCOME_UNKNOWN", "BANK_NO_USABLE_ANSWER"),
        arguments(okJson("""
            {"authorized": true, "authorization_code": "4111110000000123"}
            """), "outcome_unknown", "OUTCOME_UNKNOWN", "BANK_NO_USABLE_ANSWER"),
        arguments(okJson("""
            {"authorized": true, "authorization_code": "%s\\u0000"}
            """.formatted(AUTHORIZATION_CODE)),
            "outcome_unknown", "OUTCOME_UNKNOWN", "BANK_NO_USABLE_ANSWER"));
  }

  private void stubAuthorizingBank() {
    bank.stubFor(post("/payments").willReturn(okJson("""
        {"authorized": true, "authorization_code": "%s"}
        """.formatted(AUTHORIZATION_CODE))));
  }

  private static void assertStoredRequest(Map<String, Object> stored, String merchantId,
      String key) {
    assertThat(stored)
        .containsEntry("merchant_id", merchantId)
        .containsEntry("idempotency_key", key)
        .containsEntry("card_last_four", "0123")
        .containsEntry("expiry_month", 4)
        .containsEntry("expiry_year", 2027)
        .containsEntry("currency", "GBP")
        .containsEntry("amount", 1050L)
        .containsEntry("created_at", NOW)
        .containsEntry("updated_at", NOW);
  }

  private static UUID paymentId(String location) {
    return UUID.fromString(location.substring(location.lastIndexOf('/') + 1));
  }

  private ResultActions postPayment(String merchantId, String key, String body)
      throws Exception {
    return postPayment(merchantId, key, body, null);
  }

  private ResultActions postPayment(String merchantId, String key, String body, String accept)
      throws Exception {
    MockHttpServletRequestBuilder request = MockMvcRequestBuilders.post("/api/v1/payments")
        .header(HttpHeaders.AUTHORIZATION, basicAuth(merchantId))
        .contentType(MediaType.APPLICATION_JSON)
        .content(body);
    if (key != null) {
      request.header("Idempotency-Key", key);
    }
    if (accept != null) {
      request.header(HttpHeaders.ACCEPT, accept);
    }
    return mvc.perform(request);
  }
}
