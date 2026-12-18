package com.checkout.payment.gateway.controller;

import static com.checkout.payment.gateway.support.TestMerchants.basicAuth;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.not;
import static org.junit.jupiter.params.provider.Arguments.arguments;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.BDDMockito.given;
import static org.mockito.BDDMockito.then;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.checkout.payment.gateway.configuration.JacksonConfiguration;
import com.checkout.payment.gateway.configuration.SecurityConfiguration;
import com.checkout.payment.gateway.configuration.ValidationConfiguration;
import com.checkout.payment.gateway.enums.PaymentStatus;
import com.checkout.payment.gateway.model.Payment;
import com.checkout.payment.gateway.service.PaymentGatewayService;
import com.checkout.payment.gateway.service.ProcessedPayment;
import com.checkout.payment.gateway.support.FixedClockConfiguration;
import java.util.UUID;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.MethodSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

@WebMvcTest(PaymentGatewayController.class)
@Import({SecurityConfiguration.class, JacksonConfiguration.class, ValidationConfiguration.class,
    FixedClockConfiguration.class})
class IdempotencyKeyFormatTest {

  private static final String VALID_BODY = """
      {"card_number": "4111110000000123", "expiry_month": 4, "expiry_year": 2027,
       "currency": "GBP", "amount": 1050, "cvv": "987"}
      """;
  private static final String REJECTED_BODY = """
      {"card_number": "4111", "expiry_month": 4, "expiry_year": 2027,
       "currency": "GBP", "amount": 1050, "cvv": "987"}
      """;
  private static final Payment PAYMENT = new Payment(UUID.randomUUID(), "merchant-a", "key-1",
      PaymentStatus.AUTHORIZED, null, null, "code", "0123", 4, 2027, "GBP", 1050L,
      FixedClockConfiguration.NOW, FixedClockConfiguration.NOW);

  @Autowired
  private MockMvc mvc;
  @MockitoBean
  private PaymentGatewayService paymentGatewayService;

  @ParameterizedTest(name = "{0}")
  @MethodSource("invalidKeys")
  void invalidKeyIsABadRequestAndNotProcessed(String description, String key) throws Exception {
    expectInvalidKey(mvc.perform(payment(VALID_BODY).header("Idempotency-Key", key)))
        .andExpect(content().string(not(containsString(key))));

    then(paymentGatewayService).shouldHaveNoInteractions();
  }

  static Stream<Arguments> invalidKeys() {
    return Stream.of(
        arguments("of 256 characters", "k".repeat(256)),
        arguments("with a space", "order 42"),
        arguments("with a tab", "order\t42"),
        arguments("with a non-ASCII letter", "commande-é42"),
        arguments("of comma-joined values", "order-42,order-43"),
        arguments("with other punctuation", "order:42"));
  }

  @Test
  void keyThatIsTheCardNumberIsABadRequestAndNotProcessed() throws Exception {
    String cardNumber = "4111110000000123";

    expectInvalidKey(mvc.perform(payment(VALID_BODY).header("Idempotency-Key", cardNumber)))
        .andExpect(content().string(not(containsString(cardNumber))));

    then(paymentGatewayService).shouldHaveNoInteractions();
  }

  /** Spring Security's firewall refuses it as the header is read, with its own sanitized 400. */
  @Test
  void keyWithADeleteCharacterIsABadRequestAndNotProcessed() throws Exception {
    mvc.perform(payment(VALID_BODY).header("Idempotency-Key", "order\u007f42"))
        .andExpect(status().isBadRequest())
        .andExpect(content().contentType(MediaType.APPLICATION_PROBLEM_JSON))
        .andExpect(jsonPath("$.detail").value("The request is not well formed."));

    then(paymentGatewayService).shouldHaveNoInteractions();
  }

  @Test
  void emptyKeyIsABadRequestAndNotProcessed() throws Exception {
    expectInvalidKey(mvc.perform(payment(VALID_BODY).header("Idempotency-Key", "")));

    then(paymentGatewayService).shouldHaveNoInteractions();
  }

  @Test
  void missingKeyIsABadRequestAndNotProcessed() throws Exception {
    expectInvalidKey(mvc.perform(payment(VALID_BODY)));

    then(paymentGatewayService).shouldHaveNoInteractions();
  }

  @ParameterizedTest
  @CsvSource({"order-42, order-42", "order-42, order-43"})
  void keySentTwiceIsABadRequestAndNotProcessed(String first, String second) throws Exception {
    expectInvalidKey(mvc.perform(payment(VALID_BODY)
        .header("Idempotency-Key", first)
        .header("Idempotency-Key", second)));

    then(paymentGatewayService).shouldHaveNoInteractions();
  }

  @ParameterizedTest
  @MethodSource("validKeys")
  void validKeyIsPassedOnExactlyAsSent(String key) throws Exception {
    given(paymentGatewayService.process(any(), any(), any()))
        .willReturn(new ProcessedPayment(PAYMENT, false));

    mvc.perform(payment(VALID_BODY).header("Idempotency-Key", key))
        .andExpect(status().isCreated());

    then(paymentGatewayService).should().process(eq("merchant-a"), eq(key), any());
  }

  static Stream<String> validKeys() {
    return Stream.of("0b7c9e52-5a8e-4c5e-9d3a-2f1e6b8c7d40", "Order_42.v-1", "k",
        "k".repeat(255), "1042", "4111110000000124");
  }

  @Test
  void authenticationIsCheckedBeforeTheKey() throws Exception {
    mvc.perform(post("/api/v1/payments")
            .header("Idempotency-Key", "")
            .contentType(MediaType.APPLICATION_JSON)
            .content(VALID_BODY))
        .andExpect(status().isUnauthorized());

    then(paymentGatewayService).shouldHaveNoInteractions();
  }

  @Test
  void anUnreadableBodyIsReportedBeforeTheKey() throws Exception {
    mvc.perform(payment("{not json").header("Idempotency-Key", ""))
        .andExpect(status().isBadRequest())
        .andExpect(jsonPath("$.type").doesNotExist());

    then(paymentGatewayService).shouldHaveNoInteractions();
  }

  @Test
  void aRejectedBodyIsReportedBeforeTheKey() throws Exception {
    mvc.perform(payment(REJECTED_BODY).header("Idempotency-Key", ""))
        .andExpect(status().isUnprocessableContent())
        .andExpect(jsonPath("$.type").value("/problems/payment-rejected"));

    then(paymentGatewayService).shouldHaveNoInteractions();
  }

  @Test
  void bodyIsReadBeforeItIsValidated() throws Exception {
    mvc.perform(payment("{\"card_number\": \"4111\", \"amount\": 10.9}")
            .header("Idempotency-Key", "order-42"))
        .andExpect(status().isBadRequest());

    then(paymentGatewayService).shouldHaveNoInteractions();
  }

  private static MockHttpServletRequestBuilder payment(String body) {
    return post("/api/v1/payments")
        .header(HttpHeaders.AUTHORIZATION, basicAuth("merchant-a"))
        .contentType(MediaType.APPLICATION_JSON)
        .content(body);
  }

  private static ResultActions expectInvalidKey(ResultActions response) throws Exception {
    return response
        .andExpect(status().isBadRequest())
        .andExpect(content().contentType(MediaType.APPLICATION_PROBLEM_JSON))
        .andExpect(jsonPath("$.type").value("/problems/invalid-idempotency-key"))
        .andExpect(jsonPath("$.status").value(400));
  }
}
