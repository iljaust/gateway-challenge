package com.checkout.payment.gateway.controller;

import com.checkout.payment.gateway.model.IdempotencyKey;
import com.checkout.payment.gateway.model.Payment;
import com.checkout.payment.gateway.model.PaymentResponse;
import com.checkout.payment.gateway.model.PostPaymentRequest;
import com.checkout.payment.gateway.service.PaymentGatewayService;
import com.checkout.payment.gateway.service.ProcessedPayment;
import jakarta.validation.Valid;
import java.net.URI;
import java.util.UUID;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * The contract is docs/openapi.yaml. The authenticated principal's name is the merchant id (see
 * SecurityConfiguration).
 */
@RestController
@RequestMapping(PaymentGatewayController.PAYMENTS_PATH)
public class PaymentGatewayController {

  static final String PAYMENTS_PATH = "/api/v1/payments";
  static final String IDEMPOTENT_REPLAYED = "Idempotent-Replayed";

  private final PaymentGatewayService paymentGatewayService;

  public PaymentGatewayController(PaymentGatewayService paymentGatewayService) {
    this.paymentGatewayService = paymentGatewayService;
  }

  /**
   * The body is read and validated before the key is checked. Declaring the response type lets an
   * unacceptable Accept header be refused before the bank is called, not after.
   */
  @PostMapping(produces = MediaType.APPLICATION_JSON_VALUE)
  public ResponseEntity<PaymentResponse> processPayment(
      @RequestHeader(name = IdempotencyKey.HEADER, required = false) String idempotencyKey,
      @Valid @RequestBody PostPaymentRequest request, Authentication merchant) {
    ProcessedPayment processed = paymentGatewayService.process(merchant.getName(),
        new IdempotencyKey(idempotencyKey).notTheCardNumber(request.cardNumber()).value(),
        request);
    Payment payment = processed.payment();
    return ResponseEntity.created(URI.create(PAYMENTS_PATH + "/" + payment.id()))
        .headers(headers -> {
          if (processed.replayed()) {
            headers.set(IDEMPOTENT_REPLAYED, "true");
          }
        })
        .body(PaymentResponse.from(payment));
  }

  @GetMapping("/{id}")
  public ResponseEntity<PaymentResponse> getPayment(@PathVariable UUID id,
      Authentication merchant) {
    Payment payment = paymentGatewayService.getPayment(id, merchant.getName());
    return ResponseEntity.ok(PaymentResponse.from(payment));
  }
}
