package com.checkout.payment.gateway.service;

import com.checkout.payment.gateway.client.BankClient;
import com.checkout.payment.gateway.client.BankResult;
import com.checkout.payment.gateway.enums.DeclineReason;
import com.checkout.payment.gateway.enums.FailureDetail;
import com.checkout.payment.gateway.enums.PaymentStatus;
import com.checkout.payment.gateway.exception.CardExpiredException;
import com.checkout.payment.gateway.exception.IdempotencyKeyReusedException;
import com.checkout.payment.gateway.exception.PaymentInProgressException;
import com.checkout.payment.gateway.exception.PaymentNotFoundException;
import com.checkout.payment.gateway.logging.LogContext;
import com.checkout.payment.gateway.model.BankPaymentRequest;
import com.checkout.payment.gateway.model.Payment;
import com.checkout.payment.gateway.model.PostPaymentRequest;
import com.checkout.payment.gateway.repository.PaymentsRepository;
import io.micrometer.core.instrument.MeterRegistry;
import java.time.Clock;
import java.time.Instant;
import java.time.YearMonth;
import java.time.ZoneOffset;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

@Service
public class PaymentGatewayService {

  private static final Logger log = LoggerFactory.getLogger(PaymentGatewayService.class);

  private final PaymentsRepository repository;
  private final BankClient bankClient;
  private final Clock clock;
  private final PaymentMetrics metrics;

  public PaymentGatewayService(PaymentsRepository repository, BankClient bankClient, Clock clock,
      MeterRegistry meterRegistry) {
    this.repository = repository;
    this.bankClient = bankClient;
    this.clock = clock;
    this.metrics = new PaymentMetrics(meterRegistry);
  }

  /**
   * Commits the PENDING row before calling the bank, so every bank call has a record, and the
   * unique idempotency key lets only one request per key make that call.
   */
  public ProcessedPayment process(String merchantId, String idempotencyKey,
      PostPaymentRequest request) {
    if (request.cardExpiredBefore(YearMonth.now(clock.withZone(ZoneOffset.UTC)))) {
      throw new CardExpiredException();
    }
    Payment pending = Payment.pending(UUID.randomUUID(), merchantId, idempotencyKey, request,
        clock.instant());
    if (!repository.insertPending(pending)) {
      return repeat(repository.findByIdempotencyKey(merchantId, idempotencyKey).orElseThrow(),
          request);
    }
    LogContext.paymentId(pending.id());

    BankResult result = metrics.timeBankRequest(
        () -> bankClient.authorize(BankPaymentRequest.from(request)));
    Payment completed = complete(pending, result);
    metrics.completed(completed);
    logOutcome(completed);
    return ProcessedPayment.created(completed);
  }

  /**
   * A different request is refused even while the first is in flight: retrying cannot help. A
   * payment left in flight, for example by a crash during the bank call, stays so until it is
   * reconciled with the bank.
   */
  private ProcessedPayment repeat(Payment original, PostPaymentRequest request) {
    LogContext.paymentId(original.id());
    if (!original.matches(request)) {
      throw new IdempotencyKeyReusedException();
    }
    if (original.status() == PaymentStatus.PENDING) {
      throw new PaymentInProgressException();
    }
    return ProcessedPayment.replayed(original);
  }

  /** Every result the bank client can return ends the payment: none is ever Rejected. */
  private Payment complete(Payment pending, BankResult result) {
    Instant now = clock.instant();
    Payment completed = switch (result.outcome()) {
      case AUTHORIZED -> pending.authorized(result.authorizationCode(), now);
      case DECLINED -> pending.declined(DeclineReason.ISSUER_DECLINED, null, now);
      case UNAVAILABLE -> pending.declined(DeclineReason.BANK_UNAVAILABLE, null, now);
      case TIMEOUT ->
          pending.declined(DeclineReason.OUTCOME_UNKNOWN, FailureDetail.BANK_TIMEOUT, now);
      case NO_USABLE_ANSWER ->
          pending.declined(DeclineReason.OUTCOME_UNKNOWN, FailureDetail.BANK_NO_USABLE_ANSWER, now);
    };
    repository.complete(completed);
    return completed;
  }

  public Payment getPayment(UUID id, String merchantId) {
    Payment payment = repository.findForMerchant(id, merchantId)
        .orElseThrow(PaymentNotFoundException::new);
    LogContext.paymentId(id);
    if (payment.status() == PaymentStatus.PENDING) {
      throw new PaymentInProgressException();
    }
    return payment;
  }

  /**
   * An unknown outcome is a warning: the bank may hold funds for a payment the merchant was told
   * is declined.
   */
  private static void logOutcome(Payment payment) {
    if (payment.status() == PaymentStatus.AUTHORIZED) {
      log.info("Payment {} authorized", payment.id());
      return;
    }
    String reason = PaymentMetrics.tag(payment.declineReason());
    if (payment.failureDetail() == null) {
      log.info("Payment {} declined: {}", payment.id(), reason);
      return;
    }
    log.warn("Payment {} declined: {} ({})", payment.id(), reason,
        PaymentMetrics.tag(payment.failureDetail()));
  }
}
