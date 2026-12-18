package com.checkout.payment.gateway.client;

import com.checkout.payment.gateway.client.BankResult.Outcome;
import com.checkout.payment.gateway.model.BankPaymentRequest;
import com.checkout.payment.gateway.model.BankPaymentResponse;
import java.net.ConnectException;
import java.net.http.HttpClient;
import java.net.http.HttpConnectTimeoutException;
import java.net.http.HttpTimeoutException;
import java.util.regex.Pattern;
import org.springframework.boot.http.client.ClientHttpRequestFactoryBuilder;
import org.springframework.boot.http.client.HttpClientSettings;
import org.springframework.boot.http.client.HttpRedirects;
import org.springframework.http.HttpStatus;
import org.springframework.http.InvalidMediaTypeException;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;

@Component
class HttpBankClient implements BankClient {

  /** The simulator's codes are UUIDs; another bank's format must be confirmed before reuse. */
  private static final Pattern AUTHORIZATION_CODE = Pattern.compile(
      "\\p{XDigit}{8}-\\p{XDigit}{4}-\\p{XDigit}{4}-\\p{XDigit}{4}-\\p{XDigit}{12}");

  private final RestClient restClient;

  HttpBankClient(RestClient.Builder builder, BankProperties bank) {
    this.restClient = builder
        .baseUrl(bank.baseUrl())
        // Named rather than detected, so test-only HTTP libraries on the classpath cannot swap
        // the client whose timeouts and redirect handling the tests are meant to prove.
        .requestFactory(ClientHttpRequestFactoryBuilder.jdk()
            // Over plain http the JDK client would otherwise offer an h2c upgrade, which servers
            // may reset instead of ignoring.
            .withHttpClientCustomizer(client -> client.version(HttpClient.Version.HTTP_1_1))
            .build(HttpClientSettings.defaults()
                .withTimeouts(bank.connectTimeout(), bank.readTimeout())
                // A followed redirect would resend the card number and CVV to another host.
                .withRedirects(HttpRedirects.DONT_FOLLOW)))
        .build();
  }

  /** Never throws for anything the bank does: every answer, or the lack of one, is a result. */
  @Override
  public BankResult authorize(BankPaymentRequest request) {
    try {
      return send(request);
    } catch (RestClientException e) {
      // Only the exception's type is used: its message and causes may quote the bank's answer,
      // which may echo card data.
      return failed(e);
    } catch (InvalidMediaTypeException e) {
      // Not a RestClientException: reading the body parses the Content-Type header first.
      return BankResult.of(Outcome.NO_USABLE_ANSWER);
    }
  }

  private BankResult send(BankPaymentRequest request) {
    return restClient.post()
        .uri("/payments")
        .contentType(MediaType.APPLICATION_JSON)
        .body(request)
        .exchange((req, res) -> {
          if (res.getStatusCode().value() == HttpStatus.SERVICE_UNAVAILABLE.value()) {
            return BankResult.of(Outcome.UNAVAILABLE);
          }
          if (!res.getStatusCode().is2xxSuccessful()) {
            return BankResult.of(Outcome.NO_USABLE_ANSWER);
          }
          return interpret(res.bodyTo(BankPaymentResponse.class));
        });
  }

  private static BankResult interpret(BankPaymentResponse response) {
    if (response == null || response.authorized() == null) {
      return BankResult.of(Outcome.NO_USABLE_ANSWER);
    }
    if (!response.authorized()) {
      return BankResult.of(Outcome.DECLINED);
    }
    String code = response.authorizationCode();
    if (code == null || !AUTHORIZATION_CODE.matcher(code).matches()) {
      // An authorization nobody can reference later: the bank may hold funds all the same. The
      // code is stored, so anything else, such as the card number echoed back, is never kept.
      return BankResult.of(Outcome.NO_USABLE_ANSWER);
    }
    return BankResult.authorized(code);
  }

  private static BankResult failed(RestClientException e) {
    if (e.getCause() instanceof ConnectException
        || e.getCause() instanceof HttpConnectTimeoutException) {
      // No connection was opened, so nothing was sent.
      return BankResult.of(Outcome.UNAVAILABLE);
    }
    if (e.getCause() instanceof HttpTimeoutException) {
      return BankResult.of(Outcome.TIMEOUT);
    }
    return BankResult.of(Outcome.NO_USABLE_ANSWER);
  }
}
