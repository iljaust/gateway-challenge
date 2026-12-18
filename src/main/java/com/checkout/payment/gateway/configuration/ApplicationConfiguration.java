package com.checkout.payment.gateway.configuration;

import com.checkout.payment.gateway.client.BankProperties;
import java.time.Clock;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration
@EnableConfigurationProperties(BankProperties.class)
public class ApplicationConfiguration {

  @Bean
  Clock clock() {
    return Clock.systemUTC();
  }
}
