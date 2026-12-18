package com.checkout.payment.gateway.controller;

import static com.checkout.payment.gateway.support.TestMerchants.basicAuth;
import static com.checkout.payment.gateway.support.TestMerchants.password;
import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.params.provider.Arguments.arguments;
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
import com.checkout.payment.gateway.enums.PaymentStatus;
import com.checkout.payment.gateway.model.Payment;
import com.checkout.payment.gateway.service.PaymentGatewayService;
import java.time.Instant;
import java.util.UUID;
import java.util.stream.Stream;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.security.core.Authentication;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

@WebMvcTest(controllers = PaymentGatewayController.class,
    properties = "logging.level.org.springframework.security=TRACE")
@Import({SecurityConfiguration.class,
    MerchantAuthenticationTest.AuthenticatedMerchantController.class})
@ExtendWith(OutputCaptureExtension.class)
class MerchantAuthenticationTest {

  private static final String PAYMENT_URL = "/api/v1/payments/" + UUID.randomUUID();
  private static final String BASIC_CHALLENGE = "Basic realm=\"payment-gateway\"";

  @Autowired
  private MockMvc mvc;
  @MockitoBean
  private PaymentGatewayService paymentGatewayService;

  @BeforeEach
  void paymentExists() {
    Instant createdAt = Instant.parse("2026-12-17T10:15:30Z");
    given(paymentGatewayService.getPayment(any(), any())).willReturn(new Payment(
        UUID.randomUUID(), "merchant-a", "key-1", PaymentStatus.AUTHORIZED, null,
        null, "code", "0123", 4, 2027, "GBP", 1050L, createdAt, createdAt));
  }

  @Test
  void merchantWithValidCredentialsIsServed() throws Exception {
    mvc.perform(get(PAYMENT_URL).header(HttpHeaders.AUTHORIZATION, basicAuth("merchant-a")))
        .andExpect(status().isOk());
  }

  @Test
  void authenticatedPrincipalIsTheMerchant() throws Exception {
    mvc.perform(get("/api/v1/test/authenticated-merchant")
            .header(HttpHeaders.AUTHORIZATION, basicAuth("merchant-b")))
        .andExpect(status().isOk())
        .andExpect(content().string("merchant-b"));
  }

  @ParameterizedTest(name = "{0}")
  @MethodSource("requestsWithoutCredentials")
  void requestWithoutCredentialsIsChallengedAndNotProcessed(String description,
      MockHttpServletRequestBuilder request) throws Exception {
    mvc.perform(request)
        .andExpect(status().isUnauthorized())
        .andExpect(header().string(HttpHeaders.WWW_AUTHENTICATE, BASIC_CHALLENGE))
        .andExpect(content().contentType(MediaType.APPLICATION_PROBLEM_JSON))
        .andExpect(jsonPath("$.status").value(401))
        .andExpect(jsonPath("$.title").value("Unauthorized"));

    then(paymentGatewayService).shouldHaveNoInteractions();
  }

  static Stream<Arguments> requestsWithoutCredentials() {
    return Stream.of(
        arguments("retrieve", get(PAYMENT_URL)),
        arguments("create", post("/api/v1/payments")
            .header("Idempotency-Key", "key-1")
            .contentType(MediaType.APPLICATION_JSON)
            .content("{}")));
  }

  @ParameterizedTest(name = "{0}")
  @MethodSource("wrongCredentials")
  void wrongCredentialsAreChallengedAndNotProcessed(String description, String authorization)
      throws Exception {
    mvc.perform(get(PAYMENT_URL).header(HttpHeaders.AUTHORIZATION, authorization))
        .andExpect(status().isUnauthorized())
        .andExpect(header().string(HttpHeaders.WWW_AUTHENTICATE, BASIC_CHALLENGE))
        .andExpect(content().contentType(MediaType.APPLICATION_PROBLEM_JSON))
        .andExpect(jsonPath("$.status").value(401))
        .andExpect(jsonPath("$.detail").value("Valid merchant credentials are required."));

    then(paymentGatewayService).shouldHaveNoInteractions();
  }

  static Stream<Arguments> wrongCredentials() {
    return Stream.of(
        arguments("wrong password", basicAuth("merchant-a", "not-the-password")),
        arguments("another merchant's password", basicAuth("merchant-a", password("merchant-b"))),
        arguments("unknown merchant", basicAuth("merchant-c", password("merchant-a"))),
        arguments("empty password", basicAuth("merchant-a", "")),
        arguments("not Base64", "Basic not-base64!"),
        arguments("no colon", "Basic bWVyY2hhbnQtYQ=="),
        arguments("a bearer token", "Bearer some-token"));
  }

  @Test
  void noSessionIsCreated() throws Exception {
    mvc.perform(get(PAYMENT_URL).header(HttpHeaders.AUTHORIZATION, basicAuth("merchant-a")))
        .andExpect(status().isOk())
        .andExpect(header().doesNotExist(HttpHeaders.SET_COOKIE))
        .andExpect(result -> assertThat(result.getRequest().getSession(false)).isNull());
  }

  @Test
  void passwordsAreNeverLogged(CapturedOutput output) throws Exception {
    mvc.perform(get(PAYMENT_URL).header(HttpHeaders.AUTHORIZATION, basicAuth("merchant-a")));
    mvc.perform(get(PAYMENT_URL)
        .header(HttpHeaders.AUTHORIZATION, basicAuth("merchant-b", "a-wrong-password")));

    assertThat(output.getAll()).isNotEmpty()
        .doesNotContain(password("merchant-a"), password("merchant-b"), "a-wrong-password",
            basicAuth("merchant-a").substring("Basic ".length()));
  }

  /** Shows the principal name that downstream code will use as the merchant id. */
  @RestController
  static class AuthenticatedMerchantController {

    @GetMapping("/api/v1/test/authenticated-merchant")
    String authenticatedMerchant(Authentication authentication) {
      return authentication.getName();
    }
  }
}
