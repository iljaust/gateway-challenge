package com.checkout.payment.gateway.controller;

import static com.checkout.payment.gateway.support.TestMerchants.basicAuth;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.containsStringIgnoringCase;
import static org.hamcrest.Matchers.not;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.BDDMockito.given;
import static org.mockito.BDDMockito.then;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.checkout.payment.gateway.configuration.SecurityConfiguration;
import com.checkout.payment.gateway.enums.DeclineReason;
import com.checkout.payment.gateway.enums.FailureDetail;
import com.checkout.payment.gateway.enums.PaymentStatus;
import com.checkout.payment.gateway.exception.IdempotencyKeyReusedException;
import com.checkout.payment.gateway.exception.PaymentInProgressException;
import com.checkout.payment.gateway.exception.PaymentNotFoundException;
import com.checkout.payment.gateway.model.Payment;
import com.checkout.payment.gateway.model.PostPaymentRequest;
import com.checkout.payment.gateway.service.PaymentGatewayService;
import com.checkout.payment.gateway.service.ProcessedPayment;
import com.checkout.payment.gateway.support.FixedClockConfiguration;
import java.time.Instant;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;

@WebMvcTest(PaymentGatewayController.class)
@Import({SecurityConfiguration.class, FixedClockConfiguration.class})
class PaymentGatewayControllerTest {

  private static final String CARD_NUMBER = "4111110000000123";
  private static final String CVV = "987";
  private static final String AUTHORIZATION_CODE = "0bb07405-6d44-4b50-a8f4-2b1d2a3c4e5f";
  private static final String REQUEST_BODY = """
      {
        "card_number": "%s",
        "expiry_month": 4,
        "expiry_year": 2027,
        "currency": "GBP",
        "amount": 1050,
        "cvv": "%s"
      }
      """.formatted(CARD_NUMBER, CVV);

  @Autowired
  private MockMvc mvc;
  @MockitoBean
  private PaymentGatewayService paymentGatewayService;

  @Test
  void authorizedPaymentIsCreatedWithItsLocationAndMaskedCard() throws Exception {
    Payment payment = authorizedPayment();
    given(paymentGatewayService.process("merchant-a", "key-1",
        new PostPaymentRequest(CARD_NUMBER, 4, 2027, "GBP", 1050L, CVV)))
        .willReturn(new ProcessedPayment(payment, false));

    ResultActions response = mvc.perform(post("/api/v1/payments")
            .header(HttpHeaders.AUTHORIZATION, basicAuth("merchant-a"))
            .header("Idempotency-Key", "key-1")
            .contentType(MediaType.APPLICATION_JSON)
            .content(REQUEST_BODY))
        .andExpect(status().isCreated())
        .andExpect(header().string(HttpHeaders.LOCATION, "/api/v1/payments/" + payment.id()))
        .andExpect(header().doesNotExist("Idempotent-Replayed"));

    expectMaskedAuthorizedPayment(response, payment);
  }

  @Test
  void replayIsAnsweredLikeTheOriginalAndMarkedAsAReplay() throws Exception {
    Payment payment = declinedPayment(DeclineReason.ISSUER_DECLINED, null);
    given(paymentGatewayService.process("merchant-a", "key-1",
        new PostPaymentRequest(CARD_NUMBER, 4, 2027, "GBP", 1050L, CVV)))
        .willReturn(new ProcessedPayment(payment, true));

    ResultActions response = mvc.perform(post("/api/v1/payments")
            .header(HttpHeaders.AUTHORIZATION, basicAuth("merchant-a"))
            .header("Idempotency-Key", "key-1")
            .contentType(MediaType.APPLICATION_JSON)
            .content(REQUEST_BODY))
        .andExpect(status().isCreated())
        .andExpect(header().string(HttpHeaders.LOCATION, "/api/v1/payments/" + payment.id()))
        .andExpect(header().string("Idempotent-Replayed", "true"));

    expectMaskedDeclinedPayment(response, payment, "issuer_declined");
  }

  @Test
  void keyReusedWithADifferentRequestIsUnprocessable() throws Exception {
    given(paymentGatewayService.process(any(), any(), any()))
        .willThrow(new IdempotencyKeyReusedException());

    mvc.perform(post("/api/v1/payments")
            .header(HttpHeaders.AUTHORIZATION, basicAuth("merchant-a"))
            .header("Idempotency-Key", "key-1")
            .contentType(MediaType.APPLICATION_JSON)
            .content(REQUEST_BODY))
        .andExpect(status().isUnprocessableContent())
        .andExpect(content().contentType(MediaType.APPLICATION_PROBLEM_JSON))
        .andExpect(jsonPath("$.type").value("/problems/idempotency-key-reused"))
        .andExpect(jsonPath("$.title").value("Idempotency-Key reused"))
        .andExpect(jsonPath("$.status").value(422))
        .andExpect(jsonPath("$.errors").doesNotExist())
        .andExpect(header().doesNotExist(HttpHeaders.RETRY_AFTER));
  }

  @Test
  void requestWhileTheFirstWithItsKeyIsInFlightIsToldToRetryLater() throws Exception {
    given(paymentGatewayService.process(any(), any(), any()))
        .willThrow(new PaymentInProgressException());

    mvc.perform(post("/api/v1/payments")
            .header(HttpHeaders.AUTHORIZATION, basicAuth("merchant-a"))
            .header("Idempotency-Key", "key-1")
            .contentType(MediaType.APPLICATION_JSON)
            .content(REQUEST_BODY))
        .andExpect(status().isConflict())
        .andExpect(header().string(HttpHeaders.RETRY_AFTER, "2"))
        .andExpect(content().contentType(MediaType.APPLICATION_PROBLEM_JSON))
        .andExpect(jsonPath("$.type").value("/problems/payment-in-progress"))
        .andExpect(jsonPath("$.title").value("Payment in progress"))
        .andExpect(jsonPath("$.status").value(409))
        .andExpect(jsonPath("$.id").doesNotExist())
        .andExpect(content().string(not(containsString(CARD_NUMBER))));
  }

  @ParameterizedTest
  @CsvSource({
      "ISSUER_DECLINED, , issuer_declined",
      "BANK_UNAVAILABLE, , bank_unavailable",
      "OUTCOME_UNKNOWN, BANK_TIMEOUT, outcome_unknown",
      "OUTCOME_UNKNOWN, BANK_NO_USABLE_ANSWER, outcome_unknown"})
  void declinedPaymentIsCreatedWithItsReasonButNotWhatCausedIt(DeclineReason reason,
      FailureDetail failureDetail, String expectedReason) throws Exception {
    Payment payment = declinedPayment(reason, failureDetail);
    given(paymentGatewayService.process("merchant-a", "key-1",
        new PostPaymentRequest(CARD_NUMBER, 4, 2027, "GBP", 1050L, CVV)))
        .willReturn(new ProcessedPayment(payment, false));

    ResultActions response = mvc.perform(post("/api/v1/payments")
            .header(HttpHeaders.AUTHORIZATION, basicAuth("merchant-a"))
            .header("Idempotency-Key", "key-1")
            .contentType(MediaType.APPLICATION_JSON)
            .content(REQUEST_BODY))
        .andExpect(status().isCreated())
        .andExpect(header().string(HttpHeaders.LOCATION, "/api/v1/payments/" + payment.id()));

    expectMaskedDeclinedPayment(response, payment, expectedReason);
  }

  @Test
  void merchantRetrievesItsOwnDeclinedPayment() throws Exception {
    Payment payment = declinedPayment(DeclineReason.OUTCOME_UNKNOWN, FailureDetail.BANK_TIMEOUT);
    given(paymentGatewayService.getPayment(payment.id(), "merchant-a")).willReturn(payment);

    ResultActions response = mvc.perform(get("/api/v1/payments/" + payment.id())
            .header(HttpHeaders.AUTHORIZATION, basicAuth("merchant-a")))
        .andExpect(status().isOk());

    expectMaskedDeclinedPayment(response, payment, "outcome_unknown");
  }

  @Test
  void retrievingAPaymentStillInFlightIsToldToRetryLater() throws Exception {
    UUID id = UUID.randomUUID();
    given(paymentGatewayService.getPayment(id, "merchant-a"))
        .willThrow(new PaymentInProgressException());

    mvc.perform(get("/api/v1/payments/" + id)
            .header(HttpHeaders.AUTHORIZATION, basicAuth("merchant-a")))
        .andExpect(status().isConflict())
        .andExpect(header().string(HttpHeaders.RETRY_AFTER, "2"))
        .andExpect(content().contentType(MediaType.APPLICATION_PROBLEM_JSON))
        .andExpect(jsonPath("$.type").value("/problems/payment-in-progress"))
        .andExpect(jsonPath("$.title").value("Payment in progress"))
        .andExpect(jsonPath("$.status").value(409))
        .andExpect(jsonPath("$.detail").value(not(containsString(id.toString()))))
        .andExpect(jsonPath("$.id").doesNotExist());
  }

  @Test
  void requestWithoutIdempotencyKeyIsABadRequestAndNotProcessed() throws Exception {
    mvc.perform(post("/api/v1/payments")
            .header(HttpHeaders.AUTHORIZATION, basicAuth("merchant-a"))
            .contentType(MediaType.APPLICATION_JSON)
            .content(REQUEST_BODY))
        .andExpect(status().isBadRequest())
        .andExpect(content().contentType(MediaType.APPLICATION_PROBLEM_JSON))
        .andExpect(jsonPath("$.status").value(400));

    then(paymentGatewayService).shouldHaveNoInteractions();
  }

  @Test
  void merchantRetrievesItsOwnPayment() throws Exception {
    Payment payment = authorizedPayment();
    given(paymentGatewayService.getPayment(payment.id(), "merchant-a")).willReturn(payment);

    ResultActions response = mvc.perform(get("/api/v1/payments/" + payment.id())
            .header(HttpHeaders.AUTHORIZATION, basicAuth("merchant-a")))
        .andExpect(status().isOk());

    expectMaskedAuthorizedPayment(response, payment);
  }

  @Test
  void paymentUnknownToTheMerchantIsNotFound() throws Exception {
    UUID id = UUID.randomUUID();
    given(paymentGatewayService.getPayment(id, "merchant-b"))
        .willThrow(new PaymentNotFoundException());

    expectPaymentNotFound(mvc.perform(get("/api/v1/payments/" + id)
        .header(HttpHeaders.AUTHORIZATION, basicAuth("merchant-b"))));
  }

  @Test
  void malformedPaymentIdIsNotFound() throws Exception {
    expectPaymentNotFound(mvc.perform(get("/api/v1/payments/not-a-payment-id")
        .header(HttpHeaders.AUTHORIZATION, basicAuth("merchant-a"))));

    then(paymentGatewayService).shouldHaveNoInteractions();
  }

  private static void expectMaskedAuthorizedPayment(ResultActions response, Payment payment)
      throws Exception {
    response
        .andExpect(content().contentType(MediaType.APPLICATION_JSON))
        .andExpect(jsonPath("$.id").value(payment.id().toString()))
        .andExpect(jsonPath("$.status").value("Authorized"))
        .andExpect(jsonPath("$.card_number_last_four").value("0123"))
        .andExpect(jsonPath("$.expiry_month").value(4))
        .andExpect(jsonPath("$.expiry_year").value(2027))
        .andExpect(jsonPath("$.currency").value("GBP"))
        .andExpect(jsonPath("$.amount").value(1050))
        .andExpect(jsonPath("$.length()").value(7))
        .andExpect(content().string(not(containsString(CARD_NUMBER))))
        .andExpect(content().string(not(containsString(AUTHORIZATION_CODE))));
  }

  private static void expectMaskedDeclinedPayment(ResultActions response, Payment payment,
      String expectedReason) throws Exception {
    response
        .andExpect(content().contentType(MediaType.APPLICATION_JSON))
        .andExpect(jsonPath("$.id").value(payment.id().toString()))
        .andExpect(jsonPath("$.status").value("Declined"))
        .andExpect(jsonPath("$.decline_reason").value(expectedReason))
        .andExpect(jsonPath("$.card_number_last_four").value("0123"))
        .andExpect(jsonPath("$.expiry_month").value(4))
        .andExpect(jsonPath("$.expiry_year").value(2027))
        .andExpect(jsonPath("$.currency").value("GBP"))
        .andExpect(jsonPath("$.amount").value(1050))
        .andExpect(jsonPath("$.length()").value(8))
        .andExpect(content().string(not(containsString(CARD_NUMBER))))
        .andExpect(content().string(not(containsStringIgnoringCase("timeout"))))
        .andExpect(content().string(not(containsStringIgnoringCase("usable"))));
  }

  private static void expectPaymentNotFound(ResultActions response) throws Exception {
    response
        .andExpect(status().isNotFound())
        .andExpect(content().contentType(MediaType.APPLICATION_PROBLEM_JSON))
        .andExpect(jsonPath("$.status").value(404))
        .andExpect(jsonPath("$.title").value("Payment not found"));
  }

  private static Payment authorizedPayment() {
    Instant createdAt = Instant.parse("2026-12-17T10:15:30Z");
    return new Payment(UUID.randomUUID(), "merchant-a", "key-1", PaymentStatus.AUTHORIZED, null,
        null, AUTHORIZATION_CODE, "0123", 4, 2027, "GBP", 1050L,
        createdAt, createdAt.plusSeconds(1));
  }

  private static Payment declinedPayment(DeclineReason reason, FailureDetail failureDetail) {
    Instant createdAt = Instant.parse("2026-12-17T10:15:30Z");
    return new Payment(UUID.randomUUID(), "merchant-a", "key-1", PaymentStatus.DECLINED, reason,
        failureDetail, null, "0123", 4, 2027, "GBP", 1050L,
        createdAt, createdAt.plusSeconds(1));
  }
}
