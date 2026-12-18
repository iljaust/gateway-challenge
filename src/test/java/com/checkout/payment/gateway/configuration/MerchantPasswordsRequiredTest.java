package com.checkout.payment.gateway.configuration;

import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.checkout.payment.gateway.PaymentGatewayApplication;
import org.junit.jupiter.api.Test;
import org.springframework.boot.builder.SpringApplicationBuilder;

/** Starts from the shipped application.yaml alone, without the tests' demo passwords. */
class MerchantPasswordsRequiredTest {

  @Test
  void gatewayRefusesToStartWithoutAMerchantPassword() {
    SpringApplicationBuilder gateway = new SpringApplicationBuilder(PaymentGatewayApplication.class)
        .properties(
            "spring.config.location=classpath:/application.yaml",
            "server.port=0",
            "management.server.port=0",
            "spring.flyway.enabled=false",
            "MERCHANT_A_PASSWORD=a-password");

    assertThatThrownBy(gateway::run).rootCause()
        .hasMessage("gateway.security.merchants.merchant-b must not be blank");
  }
}
