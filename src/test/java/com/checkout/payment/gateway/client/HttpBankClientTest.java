package com.checkout.payment.gateway.client;

import static com.github.tomakehurst.wiremock.client.WireMock.equalTo;
import static com.github.tomakehurst.wiremock.client.WireMock.equalToJson;
import static com.github.tomakehurst.wiremock.client.WireMock.okJson;
import static com.github.tomakehurst.wiremock.client.WireMock.post;
import static com.github.tomakehurst.wiremock.client.WireMock.postRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.urlEqualTo;
import static org.assertj.core.api.Assertions.assertThat;

import com.checkout.payment.gateway.model.BankPaymentRequest;
import com.checkout.payment.gateway.model.PostPaymentRequest;
import org.springframework.boot.test.context.SpringBootTest;
import org.wiremock.spring.ConfigureWireMock;
import org.wiremock.spring.EnableWireMock;
import com.github.tomakehurst.wiremock.WireMockServer;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.wiremock.spring.InjectWireMock;

@SpringBootTest
@EnableWireMock(@ConfigureWireMock(name = "bank", baseUrlProperties = "gateway.bank.base-url"))
class HttpBankClientTest {

  private static final String AUTHORIZATION_CODE = "0bb07405-6d44-4b50-a8f4-2b1d2a3c4e5f";

  @InjectWireMock("bank")
  private WireMockServer bank;
  @Autowired
  private BankClient bankClient;

  @Test
  void paymentIsSentInTheBankWireFormat() {
    bank.stubFor(post("/payments").willReturn(okJson(authorized())));

    bankClient.authorize(BankPaymentRequest.from(
        new PostPaymentRequest("2222405343248877", 4, 2027, "GBP", 100L, "012")));

    bank.verify(postRequestedFor(urlEqualTo("/payments"))
        .withHeader("Content-Type", equalTo("application/json"))
        .withRequestBody(equalToJson("""
            {
              "card_number": "2222405343248877",
              "expiry_date": "04/2027",
              "currency": "GBP",
              "amount": 100,
              "cvv": "012"
            }
            """)));
  }

  @Test
  void bankAuthorizationYieldsItsAuthorizationCode() {
    bank.stubFor(post("/payments").willReturn(okJson(authorized())));

    BankResult result = bankClient.authorize(BankPaymentRequest.from(
        new PostPaymentRequest("2222405343248877", 12, 2030, "USD", 1L, "123")));

    assertThat(result).isEqualTo(BankResult.authorized(AUTHORIZATION_CODE));
  }

  private static String authorized() {
    return """
        {"authorized": true, "authorization_code": "%s"}
        """.formatted(AUTHORIZATION_CODE);
  }
}
