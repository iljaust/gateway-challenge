package com.checkout.payment.gateway;

import static org.assertj.core.api.Assertions.assertThat;

import com.checkout.payment.gateway.support.TestMerchants;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.HttpRequest.BodyPublishers;
import java.net.http.HttpResponse.BodyHandlers;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.SpringBootTest.WebEnvironment;
import org.springframework.boot.test.web.server.LocalManagementPort;
import org.springframework.boot.test.web.server.LocalServerPort;

/** No database is listening: the gateway runs, but cannot do its work. */
@SpringBootTest(webEnvironment = WebEnvironment.RANDOM_PORT, properties = {
    "management.server.port=0",
    "spring.datasource.url=jdbc:postgresql://127.0.0.1:1/payment_gateway",
    "spring.flyway.enabled=false",
    "gateway.bank.base-url=http://127.0.0.1:1"})
class ManagementEndpointsTest {

  private final HttpClient http = HttpClient.newHttpClient();

  @LocalServerPort
  private int apiPort;

  @LocalManagementPort
  private int managementPort;

  @Test
  void livenessIsUpWithoutTheDatabaseOrTheBank() throws Exception {
    HttpResponse<String> response = get(managementPort, "/actuator/health/liveness", null);

    assertThat(response.statusCode()).isEqualTo(200);
    assertThat(response.body()).contains("\"status\":\"UP\"");
  }

  @Test
  void readinessIsDownWithoutTheDatabase() throws Exception {
    HttpResponse<String> response = get(managementPort, "/actuator/health/readiness", null);

    assertThat(response.statusCode()).isEqualTo(503);
    assertThat(response.body()).contains("\"status\":\"DOWN\"");
  }

  @Test
  void theApiPortServesNoManagementEndpoints() throws Exception {
    String credentials = TestMerchants.basicAuth("merchant-a");

    assertThat(get(apiPort, "/actuator/health", credentials).statusCode()).isEqualTo(404);
    assertThat(get(apiPort, "/actuator/health/liveness", credentials).statusCode()).isEqualTo(404);
  }

  @Test
  void rejectedPaymentIsVisibleInPrometheusMetricsWithoutAnyBankRequestOrPayment()
      throws Exception {
    HttpResponse<String> rejected = http.send(HttpRequest.newBuilder(
            URI.create("http://localhost:" + apiPort + "/api/v1/payments"))
        .header("Authorization", TestMerchants.basicAuth("merchant-a"))
        .header("Idempotency-Key", UUID.randomUUID().toString())
        .header("Content-Type", "application/json")
        .POST(BodyPublishers.ofString("""
            {"card_number": "2222405343248877", "expiry_month": 4, "expiry_year": 2099,
             "currency": "GBP", "amount": 0, "cvv": "123"}
            """))
        .build(), BodyHandlers.ofString());
    assertThat(rejected.statusCode()).isEqualTo(422);

    HttpResponse<String> response = get(managementPort, "/actuator/prometheus", null);

    assertThat(response.statusCode()).isEqualTo(200);
    assertThat(response.headers().firstValue("Content-Type")).hasValueSatisfying(
        type -> assertThat(type).startsWith("text/plain"));
    assertThat(response.body())
        .contains("http_server_requests_seconds_count{", "status=\"422\"")
        .doesNotContain("bank_requests_seconds", "payments_total");
  }

  @Test
  void noMetricIsTaggedByMerchant() throws Exception {
    String credentials = TestMerchants.basicAuth("merchant-a");
    get(apiPort, "/api/v1/payments/" + UUID.randomUUID(), credentials);

    String metrics = get(managementPort, "/actuator/prometheus", null).body();

    assertThat(metrics).contains("uri=\"/api/v1/payments/{id}\"")
        .doesNotContainIgnoringCase("merchant");
  }

  @Test
  void theApiPortServesNoMetrics() throws Exception {
    String credentials = TestMerchants.basicAuth("merchant-a");

    assertThat(get(apiPort, "/actuator/prometheus", credentials).statusCode()).isEqualTo(404);
  }

  private HttpResponse<String> get(int port, String path, String authorization)
      throws IOException, InterruptedException {
    HttpRequest.Builder request = HttpRequest.newBuilder(
        URI.create("http://localhost:" + port + path));
    if (authorization != null) {
      request.header("Authorization", authorization);
    }
    return http.send(request.build(), BodyHandlers.ofString());
  }
}
