package com.checkout.payment.gateway.controller;

import static com.checkout.payment.gateway.support.TestMerchants.basicAuth;
import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.not;
import static org.hamcrest.Matchers.containsString;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.BDDMockito.given;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.checkout.payment.gateway.configuration.SecurityConfiguration;
import com.checkout.payment.gateway.logging.LogContext;
import com.checkout.payment.gateway.service.PaymentGatewayService;
import com.checkout.payment.gateway.support.FixedClockConfiguration;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

/**
 * The container would log a failure only after the request's log context is cleared, so the
 * gateway logs it while the merchant and payment are still known.
 */
@WebMvcTest(PaymentGatewayController.class)
@Import({SecurityConfiguration.class, FixedClockConfiguration.class})
class UnhandledFailureTest {

  private static final UUID PAYMENT_ID = UUID.fromString("7f0c2a51-4b3e-4d8a-9c61-2e5d8f1a0b37");

  @Autowired
  private MockMvc mvc;
  @MockitoBean
  private PaymentGatewayService paymentGatewayService;

  private final ListAppender<ILoggingEvent> logged = new ListAppender<>();
  private final Logger root = (Logger) LoggerFactory.getLogger(Logger.ROOT_LOGGER_NAME);

  @BeforeEach
  void captureLogs() {
    logged.start();
    root.addAppender(logged);
  }

  @AfterEach
  void stopCapturing() {
    root.detachAppender(logged);
  }

  @Test
  void isLoggedAtErrorWithItsMerchantAndPaymentAndAnsweredWithA500Problem() throws Exception {
    given(paymentGatewayService.getPayment(any(), any())).willAnswer(invocation -> {
      LogContext.paymentId(PAYMENT_ID);
      throw new IllegalStateException("database said no");
    });

    mvc.perform(get("/api/v1/payments/" + PAYMENT_ID)
            .header(HttpHeaders.AUTHORIZATION, basicAuth("merchant-a")))
        .andExpect(status().isInternalServerError())
        .andExpect(content().contentType(MediaType.APPLICATION_PROBLEM_JSON))
        .andExpect(jsonPath("$.status").value(500))
        .andExpect(content().string(not(containsString("database said no"))));

    assertThat(logged.list)
        .filteredOn(event -> event.getLevel() == Level.ERROR)
        .singleElement()
        .satisfies(event -> {
          assertThat(event.getThrowableProxy().getMessage()).isEqualTo("database said no");
          assertThat(event.getMDCPropertyMap())
              .containsEntry("merchant_id", "merchant-a")
              .containsEntry("payment_id", PAYMENT_ID.toString());
        });
  }
}
