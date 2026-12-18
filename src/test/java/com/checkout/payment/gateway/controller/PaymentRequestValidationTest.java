package com.checkout.payment.gateway.controller;

import static com.checkout.payment.gateway.support.TestMerchants.basicAuth;
import static org.hamcrest.Matchers.containsInAnyOrder;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.everyItem;
import static org.hamcrest.Matchers.is;
import static org.hamcrest.Matchers.not;
import static org.junit.jupiter.params.provider.Arguments.arguments;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.BDDMockito.given;
import static org.mockito.BDDMockito.then;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.checkout.payment.gateway.configuration.JacksonConfiguration;
import com.checkout.payment.gateway.configuration.SecurityConfiguration;
import com.checkout.payment.gateway.configuration.ValidationConfiguration;
import com.checkout.payment.gateway.enums.PaymentStatus;
import com.checkout.payment.gateway.exception.CardExpiredException;
import com.checkout.payment.gateway.model.Payment;
import com.checkout.payment.gateway.service.PaymentGatewayService;
import com.checkout.payment.gateway.service.ProcessedPayment;
import com.checkout.payment.gateway.support.FixedClockConfiguration;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.NullSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

/** The gateway's clock reads 1 December 2026, 00:00 UTC. */
@WebMvcTest(PaymentGatewayController.class)
@Import({SecurityConfiguration.class, JacksonConfiguration.class, ValidationConfiguration.class,
    FixedClockConfiguration.class})
class PaymentRequestValidationTest {

  private static final Map<String, String> VALID_FIELDS = Map.of(
      "card_number", json("4111110000000123"),
      "expiry_month", "4",
      "expiry_year", "2027",
      "currency", json("GBP"),
      "amount", "1050",
      "cvv", json("987"));

  private static final Payment PAYMENT = new Payment(UUID.randomUUID(), "merchant-a", "key-1",
      PaymentStatus.AUTHORIZED, null, null, "code", "0123", 4, 2027, "GBP", 1050L,
      FixedClockConfiguration.NOW, FixedClockConfiguration.NOW);

  @Autowired
  private MockMvc mvc;
  @MockitoBean
  private PaymentGatewayService paymentGatewayService;

  @Test
  void cardNumberWithDashesIsRejectedWithoutEchoingIt() throws Exception {
    String cardNumber = "4111-1100-0000-0123";

    expectRejected(submit(validBodyWith("card_number", json(cardNumber))))
        .andExpect(jsonPath("$.errors.length()").value(1))
        .andExpect(jsonPath("$.errors[0].field").value("card_number"))
        .andExpect(jsonPath("$.errors[0].code").value("invalid_format"))
        .andExpect(jsonPath("$.errors[0].message").isNotEmpty())
        .andExpect(content().string(not(containsString(cardNumber))));

    then(paymentGatewayService).shouldHaveNoInteractions();
  }

  @ParameterizedTest(name = "{0} = {1} -> {2}")
  @CsvSource(delimiter = '|', textBlock = """
      card_number  | null                  | required
      card_number  | '""'                  | invalid_format
      card_number  | '"4111110000001"'     | invalid_format
      card_number  | '"41111100000000000123"' | invalid_format
      card_number  | '"4111 1100 0000 0123"' | invalid_format
      expiry_month | null                  | required
      expiry_month | 0                     | out_of_range
      expiry_month | 13                    | out_of_range
      expiry_year  | null                  | required
      expiry_year  | 27                    | out_of_range
      expiry_year  | 10000                 | out_of_range
      currency     | null                  | required
      currency     | '"gbp"'               | unsupported
      currency     | '"JPY"'               | unsupported
      currency     | '""'                  | unsupported
      amount       | null                  | required
      amount       | 0                     | out_of_range
      amount       | -1                    | out_of_range
      cvv          | null                  | required
      cvv          | '"12"'                | invalid_format
      cvv          | '"12345"'             | invalid_format
      cvv          | '"12a"'               | invalid_format
      """)
  void fieldBreakingItsRuleIsRejected(String field, String rawJson, String code)
      throws Exception {
    expectRejected(submit(validBodyWith(field, rawJson)))
        .andExpect(jsonPath("$.errors.length()").value(1))
        .andExpect(jsonPath("$.errors[0].field").value(field))
        .andExpect(jsonPath("$.errors[0].code").value(code))
        .andExpect(jsonPath("$.errors[0].message").isNotEmpty());

    then(paymentGatewayService).shouldHaveNoInteractions();
  }

  @Test
  void cardTheServiceFindsExpiredIsRejectedOnTheExpiry() throws Exception {
    given(paymentGatewayService.process(any(), any(), any()))
        .willThrow(new CardExpiredException());

    expectRejected(submit(validBodyWith()))
        .andExpect(jsonPath("$.errors.length()").value(1))
        .andExpect(jsonPath("$.errors[0].field").value("expiry"))
        .andExpect(jsonPath("$.errors[0].code").value("expired"))
        .andExpect(jsonPath("$.errors[0].message").isNotEmpty());
  }

  /** Expiry is not among them: the service checks it. */
  @Test
  void everyFailedFieldIsReportedTogetherWithoutEchoingValues() throws Exception {
    String body = toJson(Map.of(
        "card_number", json("4111 1100 0000 0123"),
        "expiry_month", "11",
        "expiry_year", "2026",
        "currency", json("JPY"),
        "amount", "0",
        "cvv", json("98765")));

    expectRejected(submit(body))
        .andExpect(jsonPath("$.errors.length()").value(4))
        .andExpect(jsonPath("$.errors[*].field", containsInAnyOrder(
            "card_number", "currency", "amount", "cvv")))
        .andExpect(content().string(not(containsString("4111"))))
        .andExpect(content().string(not(containsString("98765"))))
        .andExpect(content().string(not(containsString("JPY"))));

    then(paymentGatewayService).shouldHaveNoInteractions();
  }

  @Test
  void absentFieldsAreEachRequired() throws Exception {
    expectRejected(submit("{}"))
        .andExpect(jsonPath("$.errors.length()").value(6))
        .andExpect(jsonPath("$.errors[*].field", containsInAnyOrder("card_number",
            "expiry_month", "expiry_year", "currency", "amount", "cvv")))
        .andExpect(jsonPath("$.errors[*].code", everyItem(is("required"))));

    then(paymentGatewayService).shouldHaveNoInteractions();
  }

  /** Characterisation: values at the edge of each rule are processed, not normalised. */
  @ParameterizedTest(name = "{0} = {1}")
  @CsvSource(delimiter = '|', textBlock = """
      card_number  | '"41111100000123"'
      card_number  | '"4111110000000000123"'
      expiry_month | 1
      expiry_month | 12
      currency     | '"USD"'
      currency     | '"EUR"'
      amount       | 1
      amount       | 9223372036854775807
      cvv          | '"012"'
      cvv          | '"0123"'
      """)
  void valueAtTheEdgeOfItsRuleIsProcessed(String field, String rawJson) throws Exception {
    expectProcessed(validBodyWith(field, rawJson));
  }

  @Test
  void cvvKeepsItsLeadingZero() throws Exception {
    expectProcessed(validBodyWith("cvv", json("012")));

    then(paymentGatewayService).should().process(eq("merchant-a"), eq("key-1"),
        argThat(request -> request.cvv().equals("012")));
  }

  /** Characterisation: Spring Boot's Jackson defaults already ignore unknown properties. */
  @Test
  void unknownFieldsAreIgnored() throws Exception {
    expectProcessed(validBodyWith("shopper_reference", json("order-42")));
  }

  @ParameterizedTest(name = "{0}")
  @MethodSource("unparseableBodies")
  void unparseableBodyIsABadRequestThatEchoesNothing(String description, String body)
      throws Exception {
    submit(body)
        .andExpect(status().isBadRequest())
        .andExpect(content().contentType(MediaType.APPLICATION_PROBLEM_JSON))
        .andExpect(jsonPath("$.status").value(400))
        .andExpect(content().string(not(containsString("4111"))))
        .andExpect(content().string(not(containsString("987"))));

    then(paymentGatewayService).shouldHaveNoInteractions();
  }

  static Stream<Arguments> unparseableBodies() {
    return Stream.of(
        arguments("not JSON", "card_number=4111110000000123&cvv=987"),
        arguments("truncated JSON", "{\"card_number\": \"4111110000000123\", \"cvv\": \"987\""),
        arguments("empty", ""),
        arguments("a JSON array", "[" + validBodyWith() + "]"),
        arguments("a fractional amount", validBodyWith("amount", "10.9")),
        arguments("an amount in exponent form", validBodyWith("amount", "1.05e3")),
        arguments("an amount beyond 64 bits", validBodyWith("amount", "9223372036854775808")),
        arguments("an amount as text", validBodyWith("amount", json("1050"))),
        arguments("a month as text", validBodyWith("expiry_month", json("4"))),
        arguments("a month of card digits",
            validBodyWith("expiry_month", json("4111110000000123"))),
        arguments("a card number as a number", validBodyWith("card_number", "4111110000000123")),
        arguments("a CVV as a number", validBodyWith("cvv", "987")),
        arguments("a card number as an object",
            validBodyWith("card_number", "{\"number\": \"4111110000000123\"}")),
        arguments("an amount sent twice", withFieldAgain("amount", "2000")),
        arguments("a card number sent twice",
            withFieldAgain("card_number", json("4111110000000123"))));
  }

  private static String withFieldAgain(String field, String rawJson) {
    String body = validBodyWith();
    return body.substring(0, body.length() - 1) + ", " + json(field) + ": " + rawJson + "}";
  }

  /** Each breaks a rule while still carrying card number 4111110000000123 and CVV 987. */
  static Stream<Arguments> rejectedBodies() {
    return Stream.of(
        arguments("a card number one digit too long",
            validBodyWith("card_number", json("41111100000001230000"))),
        arguments("a CVV with a trailing space", validBodyWith("cvv", json("987 "))),
        arguments("an unsupported currency", validBodyWith("currency", json("JPY"))));
  }

  @ParameterizedTest(name = "{0}")
  @NullSource
  @ValueSource(strings = {MediaType.TEXT_PLAIN_VALUE, MediaType.APPLICATION_XML_VALUE})
  void bodyNotSentAsJsonIsAnUnsupportedMediaTypeAndNotProcessed(String contentType)
      throws Exception {
    MockHttpServletRequestBuilder request = post("/api/v1/payments")
        .header(HttpHeaders.AUTHORIZATION, basicAuth("merchant-a"))
        .header("Idempotency-Key", "key-1")
        .content(validBodyWith());
    if (contentType != null) {
      request.contentType(contentType);
    }

    mvc.perform(request)
        .andExpect(status().isUnsupportedMediaType())
        .andExpect(content().contentType(MediaType.APPLICATION_PROBLEM_JSON))
        .andExpect(jsonPath("$.status").value(415))
        .andExpect(content().string(not(containsString("4111"))));

    then(paymentGatewayService).shouldHaveNoInteractions();
  }

  @Test
  void requestRefusedByTheFirewallIsAProblemAndNotProcessed() throws Exception {
    mvc.perform(post("/api/v1/payments;session=abc")
            .header(HttpHeaders.AUTHORIZATION, basicAuth("merchant-a"))
            .header("Idempotency-Key", "key-1")
            .contentType(MediaType.APPLICATION_JSON)
            .content(validBodyWith()))
        .andExpect(status().isBadRequest())
        .andExpect(content().contentType(MediaType.APPLICATION_PROBLEM_JSON))
        .andExpect(jsonPath("$.status").value(400))
        .andExpect(jsonPath("$.detail", not(containsString("session"))));

    then(paymentGatewayService).shouldHaveNoInteractions();
  }

  private ResultActions submit(String body) throws Exception {
    return mvc.perform(post("/api/v1/payments")
        .header(HttpHeaders.AUTHORIZATION, basicAuth("merchant-a"))
        .header("Idempotency-Key", "key-1")
        .contentType(MediaType.APPLICATION_JSON)
        .content(body));
  }

  private void expectProcessed(String body) throws Exception {
    given(paymentGatewayService.process(any(), any(), any()))
        .willReturn(new ProcessedPayment(PAYMENT, false));

    submit(body).andExpect(status().isCreated());

    then(paymentGatewayService).should().process(any(), any(), any());
  }

  private static ResultActions expectRejected(ResultActions response) throws Exception {
    return response
        .andExpect(status().isUnprocessableContent())
        .andExpect(content().contentType(MediaType.APPLICATION_PROBLEM_JSON))
        .andExpect(jsonPath("$.type").value("/problems/payment-rejected"))
        .andExpect(jsonPath("$.title").value("Rejected"))
        .andExpect(jsonPath("$.status").value(422))
        .andExpect(header().doesNotExist(HttpHeaders.LOCATION))
        .andExpect(jsonPath("$.id").doesNotExist());
  }

  /** A valid request in which each named field carries the raw JSON value that follows it. */
  private static String validBodyWith(String... fieldsAndRawJson) {
    Map<String, String> fields = new LinkedHashMap<>(VALID_FIELDS);
    for (int i = 0; i < fieldsAndRawJson.length; i += 2) {
      fields.put(fieldsAndRawJson[i], fieldsAndRawJson[i + 1]);
    }
    return toJson(fields);
  }

  private static String toJson(Map<String, String> fields) {
    return fields.entrySet().stream()
        .map(entry -> json(entry.getKey()) + ": " + entry.getValue())
        .collect(Collectors.joining(", ", "{", "}"));
  }

  private static String json(String text) {
    return '"' + text + '"';
  }
}
