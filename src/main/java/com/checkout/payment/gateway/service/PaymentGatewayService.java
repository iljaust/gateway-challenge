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
import com.checkout.payment.gateway.model.BankPaymentRequest;
import com.checkout.payment.gateway.model.Payment;
import com.checkout.payment.gateway.model.PostPaymentRequest;
import com.checkout.payment.gateway.repository.PaymentsRepository;
import java.time.Clock;
import java.time.Instant;
import java.time.YearMonth;
import java.time.ZoneOffset;
import java.util.UUID;
import org.springframework.stereotype.Service;

@Service
public class PaymentGatewayService {

  private final PaymentsRepository repository;
  private final BankClient bankClient;
  private final Clock clock;

  public PaymentGatewayService(PaymentsRepository repository, BankClient bankClient, Clock clock) {
    this.repository = repository;
    this.bankClient = bankClient;
    this.clock = clock;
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

    BankResult result = bankClient.authorize(BankPaymentRequest.from(request));
    Payment completed = complete(pending, result);
    return ProcessedPayment.created(completed);
  }

  /**
   * A different request is refused even while the first is in flight: retrying cannot help. A
   * payment left in flight, for example by a crash during the bank call, stays so until it is
   * reconciled with the bank.
   */
  private ProcessedPayment repeat(Payment original, PostPaymentRequest request) {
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
    if (payment.status() == PaymentStatus.PENDING) {
      throw new PaymentInProgressException();
    }
    return payment;
  }
}
