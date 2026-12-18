package com.checkout.payment.gateway.controller;

import static com.checkout.payment.gateway.support.TestMerchants.basicAuth;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.checkout.payment.gateway.configuration.JacksonConfiguration;
import com.checkout.payment.gateway.configuration.SecurityConfiguration;
import com.checkout.payment.gateway.configuration.ValidationConfiguration;
import com.checkout.payment.gateway.service.PaymentGatewayService;
import com.checkout.payment.gateway.support.CardDataAssertions;
import com.checkout.payment.gateway.support.FixedClockConfiguration;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.boot.webmvc.test.autoconfigure.MockMvcPrint;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

/**
 * Card data stays out of the logs even when Spring's own logging is turned up to DEBUG. MockMvc's
 * own request printing is off, and the test framework's own logging stays at INFO: they are test
 * output, not the application's logging (its context-cache counts once read "hitCount = 987").
 */
@WebMvcTest(PaymentGatewayController.class)
@AutoConfigureMockMvc(print = MockMvcPrint.NONE)
@Import({SecurityConfiguration.class, JacksonConfiguration.class, ValidationConfiguration.class,
    FixedClockConfiguration.class})
@TestPropertySource(properties = {
    "logging.level.org.springframework=DEBUG",
    "logging.level.org.springframework.test=INFO"})
@ExtendWith(OutputCaptureExtension.class)
class PaymentRequestLoggingTest {

  private static final String BODIES =
      "com.checkout.payment.gateway.controller.PaymentRequestValidationTest";

  @Autowired
  private MockMvc mvc;
  @MockitoBean
  private PaymentGatewayService paymentGatewayService;

  @ParameterizedTest(name = "{0}")
  @MethodSource(BODIES + "#unparseableBodies")
  void unreadableBodyIsNotLoggedWithItsCardData(String description, String body,
      CapturedOutput output) throws Exception {
    mvc.perform(post("/api/v1/payments")
            .header(HttpHeaders.AUTHORIZATION, basicAuth("merchant-a"))
            .header("Idempotency-Key", "key-1")
            .contentType(MediaType.APPLICATION_JSON)
            .content(body))
        .andExpect(status().isBadRequest());

    assertNoCardData(output);
  }

  @ParameterizedTest(name = "{0}")
  @MethodSource(BODIES + "#rejectedBodies")
  void rejectedBodyIsNotLoggedWithItsCardData(String description, String body,
      CapturedOutput output) throws Exception {
    mvc.perform(post("/api/v1/payments")
            .header(HttpHeaders.AUTHORIZATION, basicAuth("merchant-a"))
            .header("Idempotency-Key", "key-1")
            .contentType(MediaType.APPLICATION_JSON)
            .content(body))
        .andExpect(status().isUnprocessableContent());

    assertNoCardData(output);
  }

  private static void assertNoCardData(CapturedOutput output) {
    CardDataAssertions.assertNoCardData(output.getAll(), "4111110000000123", "987");
  }
}
