package com.checkout.payment.gateway;

import static com.checkout.payment.gateway.support.TestMerchants.basicAuth;
import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.matching;
import static com.github.tomakehurst.wiremock.client.WireMock.okJson;
import static com.github.tomakehurst.wiremock.client.WireMock.post;
import static com.github.tomakehurst.wiremock.client.WireMock.postRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.urlEqualTo;
import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.not;
import static org.junit.jupiter.params.provider.Arguments.arguments;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.checkout.payment.gateway.model.Payment;
import com.checkout.payment.gateway.model.PostPaymentRequest;
import com.checkout.payment.gateway.support.CardDataAssertions;
import com.checkout.payment.gateway.support.FixedClockConfiguration;
import com.checkout.payment.gateway.support.IntegrationTest;
import com.checkout.payment.gateway.support.PaymentsTable;
import com.github.tomakehurst.wiremock.WireMockServer;
import com.github.tomakehurst.wiremock.client.ResponseDefinitionBuilder;
import com.github.tomakehurst.wiremock.http.Fault;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Stream;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.logging.LoggingInitializationContext;
import org.springframework.boot.logging.LoggingSystem;
import org.springframework.boot.logging.LoggingSystemProperty;
import org.springframework.boot.micrometer.tracing.test.autoconfigure.AutoConfigureTracing;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.boot.webmvc.test.autoconfigure.MockMvcPrint;
import org.springframework.core.env.StandardEnvironment;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders;
import org.wiremock.spring.InjectWireMock;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Runs the {@code docker} profile so the logs are the container's JSON. The bank stub's logging
 * is quieted: it stands in for the bank and is not the gateway's own output.
 *
 * <p>Spring Boot sets logging up once per JVM, for the first test context, so it is cleaned up
 * before this context starts. Afterwards it is set up again as the default profile has it: Boot
 * keeps the JSON format in a system property that it never clears, and cached contexts reused by
 * later tests never set logging up themselves.
 */
@IntegrationTest
@ActiveProfiles("docker")
@AutoConfigureTracing
@AutoConfigureMockMvc(print = MockMvcPrint.NONE)
@TestPropertySource(properties = {
    "logging.level.org.springframework=DEBUG",
    "logging.level.com.checkout=DEBUG",
    "logging.level.org.springframework.test=INFO",
    "logging.level.WireMock=WARN"})
@ExtendWith(OutputCaptureExtension.class)
@DirtiesContext
class PaymentLogsTest {

  private static final String CARD_NUMBER = "4111110000000123";
  private static final String CVV = "7319";
  private static final String REQUEST_BODY = """
      {"card_number": "%s", "expiry_month": 4, "expiry_year": 2027, "currency": "GBP",
       "amount": 1050, "cvv": "%s"}
      """.formatted(CARD_NUMBER, CVV);
  private static final JsonMapper JSON = JsonMapper.builder().build();

  @Autowired
  private MockMvc mvc;
  @InjectWireMock("bank")
  private WireMockServer bank;
  @Autowired
  private PaymentsTable payments;

  @BeforeAll
  static void letThisContextSetUpLogging() {
    LoggingSystem.get(PaymentLogsTest.class.getClassLoader()).cleanUp();
  }

  @AfterAll
  static void giveLaterTestsThePlainLogs() {
    System.clearProperty(
        LoggingSystemProperty.CONSOLE_STRUCTURED_FORMAT.getEnvironmentVariableName());
    LoggingSystem logging = LoggingSystem.get(PaymentLogsTest.class.getClassLoader());
    logging.cleanUp();
    logging.beforeInitialize();
    logging.initialize(new LoggingInitializationContext(new StandardEnvironment()), null, null);
  }

  @Test
  void everyLineOfARequestIsJsonCarryingItsTraceAndSpanAndTheMerchantAndPayment(
      CapturedOutput output) throws Exception {
    stubBank(okJson("""
        {"authorized": true, "authorization_code": "0bb07405-6d44-4b50-a8f4-2b1d2a3c4e5f"}
        """));

    int start = output.getOut().length();
    MvcResult created = postPayment();
    List<JsonNode> lines = requestLines(output, start);

    String paymentId = paymentId(created);
    assertThat(lines).isNotEmpty().allSatisfy(line -> {
      assertThat(line.at("/trace.id").asString()).matches("[0-9a-f]{32}");
      assertThat(line.at("/span.id").asString()).matches("[0-9a-f]{16}");
    });
    List<String> paymentIds = lines.stream()
        .map(line -> line.path("payment_id").asString())
        .toList();
    int known = paymentIds.indexOf(paymentId);
    int last = paymentIds.lastIndexOf(paymentId);
    assertThat(known).isNotNegative();
    assertThat(lines.subList(known, last + 1))
        .allSatisfy(line -> {
          assertThat(line.path("merchant_id").asString()).isEqualTo("merchant-a");
          assertThat(line.path("payment_id").asString()).isEqualTo(paymentId);
        })
        .anySatisfy(line -> assertThat(line.path("message").asString())
            .isEqualTo("Payment " + paymentId + " authorized"));
  }

  @Test
  void theBankReceivesTheTraceOfTheRequestThatCalledIt(CapturedOutput output) throws Exception {
    stubBank(okJson("""
        {"authorized": false}
        """));

    int start = output.getOut().length();
    postPayment();
    String traceId = requestLines(output, start).get(0).at("/trace.id").asString();

    bank.verify(postRequestedFor(urlEqualTo("/payments"))
        .withHeader("traceparent", matching("00-" + traceId + "-[0-9a-f]{16}-[0-9a-f]{2}")));
  }

  @ParameterizedTest(name = "{1}")
  @MethodSource("bankAnswers")
  void eachFinalOutcomeIsLoggedOnceAtItsLevelAndNothingAtError(
      ResponseDefinitionBuilder bankAnswer, String outcome, String level,
      CapturedOutput output) throws Exception {
    stubBank(bankAnswer);

    int start = output.getOut().length();
    MvcResult created = postPayment();
    List<JsonNode> lines = requestLines(output, start);

    String paymentId = paymentId(created);
    assertThat(lines)
        .filteredOn(line -> line.path("message").asString().contains(paymentId)
            && line.path("message").asString().contains(outcome))
        .singleElement()
        .satisfies(line -> assertThat(line.at("/log/level").asString()).isEqualTo(level));
    assertThat(lines).noneMatch(line -> line.at("/log/level").asString().equals("ERROR"));
  }

  static Stream<Arguments> bankAnswers() {
    return Stream.of(
        arguments(okJson("""
            {"authorized": true, "authorization_code": "0bb07405-6d44-4b50-a8f4-2b1d2a3c4e5f"}
            """), "authorized", "INFO"),
        arguments(okJson("""
            {"authorized": false}
            """), "issuer_declined", "INFO"),
        arguments(aResponse().withStatus(503), "bank_unavailable", "INFO"),
        arguments(aResponse().withFault(Fault.CONNECTION_RESET_BY_PEER), "outcome_unknown",
            "WARN"));
  }

  @Test
  void aRejectedPaymentIsLoggedAtInfoWithItsFailedFieldsButNotTheirValues(CapturedOutput output)
      throws Exception {
    int start = output.getOut().length();
    mvc.perform(MockMvcRequestBuilders.post("/api/v1/payments")
            .header(HttpHeaders.AUTHORIZATION, basicAuth("merchant-a"))
            .header("Idempotency-Key", UUID.randomUUID().toString())
            .contentType(MediaType.APPLICATION_JSON)
            .content(REQUEST_BODY.replace("\"GBP\"", "\"XYZ\"")
                .replace(CARD_NUMBER, CARD_NUMBER + "x")))
        .andExpect(status().isUnprocessableContent());
    List<JsonNode> lines = requestLines(output, start);

    assertThat(lines)
        .filteredOn(line -> line.path("message").asString().startsWith("Payment rejected"))
        .singleElement()
        .satisfies(line -> {
          assertThat(line.at("/log/level").asString()).isEqualTo("INFO");
          assertThat(line.path("merchant_id").asString()).isEqualTo("merchant-a");
          assertThat(line.path("message").asString())
              .contains("card_number invalid_format", "currency unsupported")
              .doesNotContain("XYZ");
        });
    CardDataAssertions.assertNoCardData(output.getAll(), CARD_NUMBER, CVV);
  }

  /** The bank echoing the card back, and a retrieval, put card data everywhere it could leak. */
  @Test
  void noLineCarriesTheCardNumberOrCvv(CapturedOutput output) throws Exception {
    stubBank(okJson("""
        {"authorized": true, "authorization_code": "0bb07405-6d44-4b50-a8f4-2b1d2a3c4e5f",
         "card_number": "%s", "cvv": "%s"}
        """.formatted(CARD_NUMBER, CVV)));

    MvcResult created = postPayment();
    mvc.perform(get(created.getResponse().getHeader(HttpHeaders.LOCATION))
            .header(HttpHeaders.AUTHORIZATION, basicAuth("merchant-a")))
        .andExpect(status().isOk());

    CardDataAssertions.assertNoCardData(output.getAll(), CARD_NUMBER, CVV);
  }

  @ParameterizedTest
  @ValueSource(strings = {CARD_NUMBER, "5d1c8a3e-9b47-4f2a-8c61-3e7f0a9b2d14\0"})
  void unusableAuthorizationCodeIsNotLogged(String code, CapturedOutput output)
      throws Exception {
    stubBank(okJson(JSON.writeValueAsString(
        Map.of("authorized", true, "authorization_code", code))));

    postPayment();

    assertThat(output.getAll()).doesNotContain(code.replace("\0", ""));
    CardDataAssertions.assertNoCardData(output.getAll(), CARD_NUMBER, CVV);
  }

  @Test
  void keyThatIsTheCardNumberIsRefusedBeforeAnythingIsStoredSentOrLogged(CapturedOutput output)
      throws Exception {
    mvc.perform(MockMvcRequestBuilders.post("/api/v1/payments")
            .header(HttpHeaders.AUTHORIZATION, basicAuth("merchant-a"))
            .header("Idempotency-Key", CARD_NUMBER)
            .contentType(MediaType.APPLICATION_JSON)
            .content(REQUEST_BODY))
        .andExpect(status().isBadRequest())
        .andExpect(jsonPath("$.type").value("/problems/invalid-idempotency-key"))
        .andExpect(content().string(not(containsString(CARD_NUMBER))));

    assertThat(payments.rowsWithKey("merchant-a", CARD_NUMBER)).isEmpty();
    bank.verify(0, postRequestedFor(urlEqualTo("/payments")));
    CardDataAssertions.assertNoCardData(output.getAll(), CARD_NUMBER, CVV);
  }

  private void stubBank(ResponseDefinitionBuilder answer) {
    bank.stubFor(post("/payments").willReturn(answer));
  }

  private MvcResult postPayment() throws Exception {
    return mvc.perform(MockMvcRequestBuilders.post("/api/v1/payments")
            .header(HttpHeaders.AUTHORIZATION, basicAuth("merchant-a"))
            .header("Idempotency-Key", UUID.randomUUID().toString())
            .contentType(MediaType.APPLICATION_JSON)
            .content(REQUEST_BODY))
        .andExpect(status().isCreated())
        .andReturn();
  }

  private static String paymentId(MvcResult created) {
    String location = created.getResponse().getHeader(HttpHeaders.LOCATION);
    return location.substring(location.lastIndexOf('/') + 1);
  }

  /**
   * Every line must be ECS JSON, whichever thread wrote it. MockMvc serves the request on the
   * test's own thread; the bank stub logs on its own.
   */
  private static List<JsonNode> requestLines(CapturedOutput output, int start) {
    String thread = Thread.currentThread().getName();
    return output.getOut().substring(start).lines()
        .map(PaymentLogsTest::ecsJson)
        .filter(line -> line.at("/process/thread/name").asString().equals(thread))
        .toList();
  }

  private static JsonNode ecsJson(String line) {
    assertThat(line).as("a log line").startsWith("{\"@timestamp\"");
    return JSON.readTree(line);
  }
}
