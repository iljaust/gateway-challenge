package com.checkout.payment.gateway.configuration;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import org.junit.jupiter.api.Test;
import org.springframework.boot.env.YamlPropertySourceLoader;
import org.springframework.core.env.PropertySource;
import org.springframework.core.io.ClassPathResource;

/** Tests run on random ports, so the shipped ports are checked where they are set. */
class ManagementPortTest {

  @Test
  void managementEndpointsHaveAPortOfTheirOwn() throws IOException {
    PropertySource<?> shipped = new YamlPropertySourceLoader()
        .load("application", new ClassPathResource("application.yaml")).get(0);

    assertThat(shipped.getProperty("server.port")).isEqualTo(8090);
    assertThat(shipped.getProperty("management.server.port")).isEqualTo(8091);
  }
}
