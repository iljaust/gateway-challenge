package com.checkout.payment.gateway;

import static org.assertj.core.api.Assertions.assertThat;

import com.checkout.payment.gateway.support.PostgresContainerConfiguration;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.HttpResponse.BodyHandlers;
import java.time.Duration;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.SpringBootTest.WebEnvironment;
import org.springframework.boot.test.web.server.LocalManagementPort;
import org.springframework.context.annotation.Import;

/** The database is up; nothing listens where the bank should be. */
@Tag("integration")
@SpringBootTest(webEnvironment = WebEnvironment.RANDOM_PORT, properties = {
    "management.server.port=0",
    "gateway.bank.base-url=http://127.0.0.1:1"})
@Import(PostgresContainerConfiguration.class)
class ReadinessWithoutTheBankTest {

  @LocalManagementPort
  private int managementPort;

  @Test
  void readinessIsUpWhileTheBankIsUnreachable() throws Exception {
    HttpResponse<String> response = HttpClient.newHttpClient().send(
        HttpRequest.newBuilder(
            URI.create("http://localhost:" + managementPort + "/actuator/health/readiness"))
            // Without one, a reply that never comes blocks the whole build instead of failing.
            .timeout(Duration.ofSeconds(10))
            .build(),
        BodyHandlers.ofString());

    assertThat(response.statusCode()).isEqualTo(200);
    assertThat(response.body()).contains("\"status\":\"UP\"");
  }
}
