package com.checkout.payment.gateway.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.catchThrowable;
import static org.junit.jupiter.params.provider.Arguments.arguments;

import com.checkout.payment.gateway.client.BankClient;
import com.checkout.payment.gateway.client.BankResult;
import com.checkout.payment.gateway.client.BankResult.Outcome;
import com.checkout.payment.gateway.enums.DeclineReason;
import com.checkout.payment.gateway.enums.FailureDetail;
import com.checkout.payment.gateway.enums.PaymentStatus;
import com.checkout.payment.gateway.exception.CardExpiredException;
import com.checkout.payment.gateway.exception.IdempotencyKeyReusedException;
import com.checkout.payment.gateway.exception.PaymentInProgressException;
import com.checkout.payment.gateway.model.BankPaymentRequest;
import com.checkout.payment.gateway.model.Payment;
import com.checkout.payment.gateway.model.PostPaymentRequest;
import com.checkout.payment.gateway.repository.PaymentsRepository;
import com.checkout.payment.gateway.support.IntegrationTest;
import com.checkout.payment.gateway.support.PaymentsTable;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.Timer;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Stream;
import javax.sql.DataSource;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.MethodSource;
import org.springframework.beans.factory.annotation.Autowired;

/** Real Postgres, because when the in-flight payment becomes visible is part of correctness. */
@IntegrationTest
class PaymentGatewayServiceTest {

  private static final Instant NOW = Instant.parse("2026-12-17T10:15:30Z");
  private static final String CARD_NUMBER = "4111110000000123";
  private static final String CVV = "987";
  private static final String AUTHORIZATION_CODE = "0bb07405-6d44-4b50-a8f4-2b1d2a3c4e5f";

  @Autowired
  private PaymentsRepository repository;
  @Autowired
  private DataSource dataSource;
  @Autowired
  private PaymentsTable payments;

  private final List<BankPaymentRequest> bankRequests = new ArrayList<>();
  private final SimpleMeterRegistry meterRegistry = new SimpleMeterRegistry();

  @Test
  void authorizedPaymentKeepsOnlyTheLastFourDigitsOfTheCard() {
    Payment payment = service(authorizingBank()).process("merchant-a", newKey(), request())
        .payment();

    assertThat(payment.status()).isEqualTo(PaymentStatus.AUTHORIZED);
    assertThat(payment.merchantId()).isEqualTo("merchant-a");
    assertThat(payment.cardLastFour()).isEqualTo("0123");
    assertThat(payment.expiryMonth()).isEqualTo(4);
    assertThat(payment.expiryYear()).isEqualTo(2027);
    assertThat(payment.currency()).isEqualTo("GBP");
    assertThat(payment.amount()).isEqualTo(1050L);
    assertThat(payment.authorizationCode()).isEqualTo(AUTHORIZATION_CODE);
    assertThat(payment.createdAt()).isEqualTo(NOW);
    assertThat(payments.row(payment.id()))
        .containsEntry("merchant_id", "merchant-a")
        .containsEntry("status", "AUTHORIZED")
        .containsEntry("decline_reason", null)
        .containsEntry("failure_detail", null)
        .containsEntry("authorization_code", AUTHORIZATION_CODE)
        .containsEntry("card_last_four", "0123")
        .containsEntry("expiry_month", 4)
        .containsEntry("expiry_year", 2027)
        .containsEntry("currency", "GBP")
        .containsEntry("amount", 1050L)
        .containsEntry("created_at", NOW)
        .containsEntry("updated_at", NOW);
  }

  @Test
  void bankIsAskedToAuthorizeTheSubmittedCard() {
    service(authorizingBank()).process("merchant-a", newKey(), request());

    assertThat(bankRequests).containsExactly(
        new BankPaymentRequest(CARD_NUMBER, "04/2027", "GBP", 1050L, CVV));
  }

  @Test
  void inFlightPaymentIsCommittedBeforeTheBankIsCalled() {
    String key = newKey();
    List<String> statusSeenByOtherConnections = new ArrayList<>();
    BankClient bank = request -> {
      statusSeenByOtherConnections.add(statusFromAnotherConnection(key));
      return BankResult.authorized(AUTHORIZATION_CODE);
    };

    service(bank).process("merchant-a", key, request());

    assertThat(statusSeenByOtherConnections).containsExactly("PENDING");
  }

  @Test
  void onlyLastFourDigitsAndExpiryOfTheCardArePersisted() {
    Payment payment = service(authorizingBank()).process("merchant-a", newKey(), request())
        .payment();

    Map<String, Object> row = payments.row(payment.id());
    assertThat(row).containsOnlyKeys("id", "merchant_id", "idempotency_key", "status",
        "decline_reason", "failure_detail", "authorization_code", "card_last_four", "expiry_month",
        "expiry_year", "currency", "amount", "created_at", "updated_at");
    assertThat(row.values()).extracting(String::valueOf)
        .noneMatch(value -> value.contains(CARD_NUMBER));
    // Random identifiers could contain the CVV's digits by chance, so they are not searched.
    assertThat(row).extractingByKeys("authorization_code", "card_last_four", "expiry_month",
            "expiry_year", "currency", "amount", "created_at", "updated_at")
        .extracting(String::valueOf)
        .noneMatch(value -> value.contains(CVV));
  }

  @Test
  void repeatOfACompletedRequestReturnsTheOriginalPaymentWithoutCallingTheBankAgain() {
    PaymentGatewayService service = service(authorizingBank());
    String key = newKey();
    ProcessedPayment original = service.process("merchant-a", key, request());

    ProcessedPayment repeat = service.process("merchant-a", key, request());

    assertThat(original.replayed()).isFalse();
    assertThat(repeat.replayed()).isTrue();
    assertThat(repeat.payment()).isEqualTo(original.payment());
    assertThat(payments.rowsWithKey("merchant-a", key)).singleElement()
        .satisfies(row -> assertThat(row).containsEntry("status", "AUTHORIZED"));
    assertThat(bankRequests).hasSize(1);
  }

  @Test
  void repeatAWeekLaterIsStillAReplay() {
    String key = newKey();
    ProcessedPayment original = service(authorizingBank()).process("merchant-a", key, request());

    ProcessedPayment repeat = service(authorizingBank(), NOW.plus(Duration.ofDays(7)))
        .process("merchant-a", key, request());

    assertThat(repeat.replayed()).isTrue();
    assertThat(repeat.payment()).isEqualTo(original.payment());
    assertThat(bankRequests).hasSize(1);
  }

  /** The clock reads 17 December 2026. */
  @ParameterizedTest(name = "expiring {0}/{1}")
  @CsvSource({"11, 2026", "12, 2025", "1, 2026"})
  void cardThatExpiredBeforeThisMonthIsRejectedWithoutStoringOrCallingTheBank(int month,
      int year) {
    String key = newKey();

    assertThatThrownBy(() -> service(authorizingBank())
        .process("merchant-a", key, requestExpiring(month, year)))
        .isInstanceOf(CardExpiredException.class);
    assertThat(payments.rowsWithKey("merchant-a", key)).isEmpty();
    assertThat(bankRequests).isEmpty();
  }

  @ParameterizedTest(name = "expiring {0}/{1}")
  @CsvSource({"12, 2026", "1, 2027"})
  void cardExpiringThisMonthOrLaterIsSentToTheBank(int month, int year) {
    Payment payment = service(authorizingBank())
        .process("merchant-a", newKey(), requestExpiring(month, year)).payment();

    assertThat(payment.status()).isEqualTo(PaymentStatus.AUTHORIZED);
    assertThat(bankRequests).hasSize(1);
  }

  @Test
  void exactRetryOnceTheExpiryMonthHasPassedIsRejectedAndTheOriginalStaysRetrievable() {
    String key = newKey();
    PostPaymentRequest expiringInDecember = requestExpiring(12, 2026);
    Payment original = service(authorizingBank(), Instant.parse("2026-12-31T23:59:59Z"))
        .process("merchant-a", key, expiringInDecember).payment();
    PaymentGatewayService inJanuary =
        service(authorizingBank(), Instant.parse("2027-01-01T00:00:00Z"));

    assertThatThrownBy(() -> inJanuary.process("merchant-a", key, expiringInDecember))
        .isInstanceOf(CardExpiredException.class);
    assertThat(original.status()).isEqualTo(PaymentStatus.AUTHORIZED);
    assertThat(inJanuary.getPayment(original.id(), "merchant-a")).isEqualTo(original);
    assertThat(payments.rowsWithKey("merchant-a", key)).singleElement()
        .satisfies(row -> assertThat(row).containsEntry("status", "AUTHORIZED"));
    assertThat(bankRequests).hasSize(1);
  }

  @Test
  void expiredCardWithAKeyUsedForADifferentRequestIsRejectedAsExpired() {
    String key = newKey();
    service(authorizingBank()).process("merchant-a", key, request());

    assertThatThrownBy(() -> service(authorizingBank())
        .process("merchant-a", key, requestExpiring(11, 2026)))
        .isInstanceOf(CardExpiredException.class);
    assertThat(payments.rowsWithKey("merchant-a", key)).singleElement()
        .satisfies(row -> assertThat(row)
            .containsEntry("expiry_month", 4)
            .containsEntry("status", "AUTHORIZED"));
    assertThat(bankRequests).hasSize(1);
  }

  @Test
  void expiredCardWithAnotherMerchantsKeyIsRejected() {
    String key = newKey();
    PostPaymentRequest december = requestExpiring(12, 2026);
    service(authorizingBank()).process("merchant-a", key, december);

    assertThatThrownBy(() -> service(authorizingBank(), Instant.parse("2027-01-01T00:00:00Z"))
        .process("merchant-b", key, december))
        .isInstanceOf(CardExpiredException.class);
    assertThat(payments.rowsWithKey("merchant-b", key)).isEmpty();
    assertThat(bankRequests).hasSize(1);
  }

  @Test
  void repeatDifferingOnlyInTheCvvIsAReplay() {
    PaymentGatewayService service = service(authorizingBank());
    String key = newKey();
    ProcessedPayment original = service.process("merchant-a", key, request());

    ProcessedPayment repeat = service.process("merchant-a", key,
        new PostPaymentRequest(CARD_NUMBER, 4, 2027, "GBP", 1050L, "988"));

    assertThat(repeat.replayed()).isTrue();
    assertThat(repeat.payment()).isEqualTo(original.payment());
    assertThat(bankRequests).hasSize(1);
  }

  @ParameterizedTest(name = "{0}")
  @MethodSource("requestsDifferingInOneStoredField")
  void keyReusedWithADifferentRequestIsRefusedWithoutCallingTheBank(String field,
      PostPaymentRequest different) {
    PaymentGatewayService service = service(authorizingBank());
    String key = newKey();
    service.process("merchant-a", key, request());

    assertThatThrownBy(() -> service.process("merchant-a", key, different))
        .isInstanceOf(IdempotencyKeyReusedException.class);
    assertThat(payments.rowsWithKey("merchant-a", key)).singleElement()
        .satisfies(row -> assertThat(row)
            .containsEntry("card_last_four", "0123")
            .containsEntry("expiry_month", 4)
            .containsEntry("expiry_year", 2027)
            .containsEntry("currency", "GBP")
            .containsEntry("amount", 1050L));
    assertThat(bankRequests).hasSize(1);
  }

  static Stream<Arguments> requestsDifferingInOneStoredField() {
    return Stream.of(
        arguments("last four", new PostPaymentRequest("4111110000000456", 4, 2027, "GBP", 1050L,
            CVV)),
        arguments("expiry month", requestExpiring(5, 2027)),
        arguments("expiry year", requestExpiring(4, 2028)),
        arguments("currency", new PostPaymentRequest(CARD_NUMBER, 4, 2027, "EUR", 1050L, CVV)),
        arguments("amount", requestForAmount(2000L)));
  }

  @Test
  void keyReusedForAnotherCardWithTheSameLastFourIsAReplay() {
    PaymentGatewayService service = service(authorizingBank());
    String key = newKey();
    ProcessedPayment original = service.process("merchant-a", key, request());

    ProcessedPayment repeat = service.process("merchant-a", key,
        new PostPaymentRequest("5555550000000123", 4, 2027, "GBP", 1050L, CVV));

    assertThat(repeat.replayed()).isTrue();
    assertThat(repeat.payment()).isEqualTo(original.payment());
    assertThat(bankRequests).hasSize(1);
  }

  @Test
  void repeatWhileTheFirstRequestIsInFlightIsToldToRetryLaterWithoutCallingTheBank() {
    String key = newKey();
    List<Throwable> repeatOutcomes = new ArrayList<>();
    PaymentGatewayService[] service = new PaymentGatewayService[1];
    service[0] = service(request -> {
      bankRequests.add(request);
      repeatOutcomes.add(catchThrowable(() -> service[0].process("merchant-a", key, request())));
      return BankResult.authorized(AUTHORIZATION_CODE);
    });

    service[0].process("merchant-a", key, request());

    assertThat(repeatOutcomes).singleElement().isInstanceOf(PaymentInProgressException.class);
    assertThat(bankRequests).hasSize(1);
  }

  @Test
  void keyReusedWithADifferentRequestIsRefusedEvenWhileTheFirstIsInFlight() {
    String key = newKey();
    List<Throwable> reuseOutcomes = new ArrayList<>();
    PaymentGatewayService[] service = new PaymentGatewayService[1];
    service[0] = service(request -> {
      bankRequests.add(request);
      reuseOutcomes.add(catchThrowable(
          () -> service[0].process("merchant-a", key, requestForAmount(2000L))));
      return BankResult.authorized(AUTHORIZATION_CODE);
    });

    service[0].process("merchant-a", key, request());

    assertThat(reuseOutcomes).singleElement().isInstanceOf(IdempotencyKeyReusedException.class);
    assertThat(bankRequests).hasSize(1);
  }

  @Test
  void sameKeyFromTwoMerchantsMakesTwoIndependentPayments() {
    PaymentGatewayService service = service(authorizingBank());
    String key = newKey();

    ProcessedPayment ofMerchantA = service.process("merchant-a", key, request());
    ProcessedPayment ofMerchantB = service.process("merchant-b", key, requestForAmount(2000L));

    assertThat(ofMerchantA.replayed()).isFalse();
    assertThat(ofMerchantB.replayed()).isFalse();
    assertThat(ofMerchantB.payment().id()).isNotEqualTo(ofMerchantA.payment().id());
    assertThat(ofMerchantB.payment().amount()).isEqualTo(2000L);
    assertThat(payments.rowsWithKey("merchant-a", key)).singleElement()
        .satisfies(row -> assertThat(row)
            .containsEntry("id", ofMerchantA.payment().id())
            .containsEntry("amount", 1050L));
    assertThat(payments.rowsWithKey("merchant-b", key)).singleElement()
        .satisfies(row -> assertThat(row)
            .containsEntry("id", ofMerchantB.payment().id())
            .containsEntry("amount", 2000L));
    assertThat(bankRequests).hasSize(2);
  }

  @Test
  void concurrentDuplicatesCallTheBankOnlyOnce() throws Exception {
    int requests = 8;
    String key = newKey();
    AtomicInteger bankCalls = new AtomicInteger();
    CountDownLatch duplicatesAnswered = new CountDownLatch(requests - 1);
    PaymentGatewayService service = service(request -> {
      bankCalls.incrementAndGet();
      // Holds the payment in flight until every other request has been answered.
      await(duplicatesAnswered);
      return BankResult.authorized(AUTHORIZATION_CODE);
    });
    CyclicBarrier start = new CyclicBarrier(requests);
    ExecutorService executor = Executors.newFixedThreadPool(requests);
    try {
      List<Future<Object>> outcomes = new ArrayList<>();
      for (int i = 0; i < requests; i++) {
        outcomes.add(executor.submit(() -> {
          start.await();
          try {
            return service.process("merchant-a", key, request());
          } catch (PaymentInProgressException e) {
            duplicatesAnswered.countDown();
            return e;
          }
        }));
      }
      List<Object> answers = new ArrayList<>();
      for (Future<Object> outcome : outcomes) {
        answers.add(outcome.get(30, TimeUnit.SECONDS));
      }

      assertThat(bankCalls).hasValue(1);
      assertThat(answers).filteredOn(ProcessedPayment.class::isInstance).hasSize(1);
      assertThat(answers).filteredOn(PaymentInProgressException.class::isInstance)
          .hasSize(requests - 1);
      assertThat(payments.rowsWithKey("merchant-a", key)).singleElement()
          .satisfies(row -> assertThat(row).containsEntry("status", "AUTHORIZED"));
    } finally {
      executor.shutdownNow();
    }
  }

  @Test
  void retrievingAPaymentStillInFlightIsToldToRetryLater() {
    Payment inFlight = inFlightSince(NOW);

    assertThatThrownBy(() -> service(authorizingBank()).getPayment(inFlight.id(), "merchant-a"))
        .isInstanceOf(PaymentInProgressException.class);
  }

  @Test
  void retrievingAPaymentLeftInFlightIsStillToldToRetryLaterADayLater() {
    Payment inFlight = inFlightSince(NOW.minus(Duration.ofDays(1)));

    assertThatThrownBy(() -> service(authorizingBank()).getPayment(inFlight.id(), "merchant-a"))
        .isInstanceOf(PaymentInProgressException.class);
    assertThat(payments.row(inFlight.id()))
        .containsEntry("status", "PENDING")
        .containsEntry("updated_at", inFlight.updatedAt());
  }

  @Test
  void repeatOfARequestLeftInFlightIsStillToldToRetryLaterADayLater() {
    Payment inFlight = inFlightSince(NOW.minus(Duration.ofDays(1)));

    assertThatThrownBy(() -> service(authorizingBank())
        .process("merchant-a", inFlight.idempotencyKey(), request()))
        .isInstanceOf(PaymentInProgressException.class);
    assertThat(payments.row(inFlight.id()))
        .containsEntry("status", "PENDING")
        .containsEntry("updated_at", inFlight.updatedAt());
    assertThat(bankRequests).isEmpty();
  }

  @ParameterizedTest
  @MethodSource("declines")
  void bankResultOtherThanAnAuthorizationIsADeclineThatSaysWhy(BankResult bankResult,
      DeclineReason reason, FailureDetail failureDetail) {
    Payment payment = service(request -> bankResult).process("merchant-a", newKey(), request())
        .payment();

    assertThat(payment.status()).isEqualTo(PaymentStatus.DECLINED);
    assertThat(payment.declineReason()).isEqualTo(reason);
    assertThat(payment.failureDetail()).isEqualTo(failureDetail);
    assertThat(payment.authorizationCode()).isNull();
    assertThat(payment.cardLastFour()).isEqualTo("0123");
    assertThat(payments.row(payment.id()))
        .containsEntry("status", "DECLINED")
        .containsEntry("decline_reason", reason.name())
        .containsEntry("failure_detail", failureDetail == null ? null : failureDetail.name())
        .containsEntry("authorization_code", null)
        .containsEntry("updated_at", NOW);
  }

  static Stream<Arguments> declines() {
    return Stream.of(
        arguments(BankResult.of(Outcome.DECLINED), DeclineReason.ISSUER_DECLINED, null),
        arguments(BankResult.of(Outcome.UNAVAILABLE), DeclineReason.BANK_UNAVAILABLE, null),
        arguments(BankResult.of(Outcome.TIMEOUT), DeclineReason.OUTCOME_UNKNOWN,
            FailureDetail.BANK_TIMEOUT),
        arguments(BankResult.of(Outcome.NO_USABLE_ANSWER), DeclineReason.OUTCOME_UNKNOWN,
            FailureDetail.BANK_NO_USABLE_ANSWER));
  }

  @Test
  void retryAfterALostBankReplyReplaysTheUnknownOutcomeWithoutAuthorizingAgain() {
    PaymentGatewayService service = service(request -> {
      bankRequests.add(request);
      return bankRequests.size() == 1
          ? BankResult.of(Outcome.TIMEOUT)
          : BankResult.authorized(AUTHORIZATION_CODE);
    });
    String key = newKey();
    Payment original = service.process("merchant-a", key, request()).payment();

    ProcessedPayment retry = service.process("merchant-a", key, request());

    assertThat(original.status()).isEqualTo(PaymentStatus.DECLINED);
    assertThat(original.declineReason()).isEqualTo(DeclineReason.OUTCOME_UNKNOWN);
    assertThat(retry.replayed()).isTrue();
    assertThat(retry.payment()).isEqualTo(original);
    assertThat(payments.rowsWithKey("merchant-a", key)).singleElement()
        .satisfies(row -> assertThat(row)
            .containsEntry("decline_reason", "OUTCOME_UNKNOWN")
            .containsEntry("authorization_code", null));
    assertThat(bankRequests).hasSize(1);
  }

  @ParameterizedTest(name = "{1} {2}")
  @MethodSource("outcomes")
  void completedPaymentIsCountedByStatusDeclineReasonAndCurrency(BankResult bankResult,
      String status, String declineReason) {
    service(request -> bankResult).process("merchant-a", newKey(), request());

    assertThat(paymentsCounted(status, declineReason, "GBP")).isEqualTo(1);
    assertThat(paymentsCompleted()).isEqualTo(1);
  }

  static Stream<Arguments> outcomes() {
    return Stream.of(
        arguments(BankResult.authorized(AUTHORIZATION_CODE), "authorized", "none"),
        arguments(BankResult.of(Outcome.DECLINED), "declined", "issuer_declined"),
        arguments(BankResult.of(Outcome.UNAVAILABLE), "declined", "bank_unavailable"),
        arguments(BankResult.of(Outcome.TIMEOUT), "declined", "outcome_unknown"),
        arguments(BankResult.of(Outcome.NO_USABLE_ANSWER), "declined",
            "outcome_unknown"));
  }

  @Test
  void replayAndRetrievalOfACompletedPaymentAddNoPaymentAndNoBankRequest() {
    String key = newKey();
    Payment payment = service(authorizingBank()).process("merchant-a", key, request()).payment();

    service(authorizingBank()).process("merchant-a", key, request());
    service(authorizingBank()).getPayment(payment.id(), "merchant-a");

    assertThat(paymentsCounted("authorized", "none", "GBP")).isEqualTo(1);
    assertThat(paymentsCompleted()).isEqualTo(1);
    assertThat(bankRequestsTimed()).isEqualTo(1);
  }

  @Test
  void refusedRequestsAddNoPaymentAndNoBankRequest() {
    String usedKey = newKey();
    service(authorizingBank()).process("merchant-a", usedKey, request());
    Payment inFlight = inFlightSince(NOW);

    catchThrowable(() -> service(authorizingBank())
        .process("merchant-a", newKey(), requestExpiring(11, 2026)));
    catchThrowable(() -> service(authorizingBank())
        .process("merchant-a", usedKey, requestForAmount(2000L)));
    catchThrowable(() -> service(authorizingBank())
        .process("merchant-a", inFlight.idempotencyKey(), request()));

    assertThat(paymentsCompleted()).isEqualTo(1);
    assertThat(bankRequestsTimed()).isEqualTo(1);
  }

  @ParameterizedTest(name = "{1}")
  @MethodSource("bankOutcomes")
  void bankRequestIsTimedByItsOutcome(BankResult bankResult, String outcome) {
    BankClient slowBank = request -> {
      sleep(Duration.ofMillis(50));
      return bankResult;
    };

    service(slowBank).process("merchant-a", newKey(), request());

    Timer timer = meterRegistry.find("bank.requests").tag("outcome", outcome).timer();
    assertThat(timer).isNotNull();
    assertThat(timer.count()).isEqualTo(1);
    assertThat(timer.totalTime(TimeUnit.MILLISECONDS)).isGreaterThanOrEqualTo(50);
    assertThat(bankRequestsTimed()).isEqualTo(1);
  }

  static Stream<Arguments> bankOutcomes() {
    return Stream.of(
        arguments(BankResult.authorized(AUTHORIZATION_CODE), "authorized"),
        arguments(BankResult.of(Outcome.DECLINED), "declined"),
        arguments(BankResult.of(Outcome.UNAVAILABLE), "unavailable"),
        arguments(BankResult.of(Outcome.TIMEOUT), "timeout"),
        arguments(BankResult.of(Outcome.NO_USABLE_ANSWER), "no_usable_answer"));
  }

  private static void sleep(Duration duration) {
    try {
      Thread.sleep(duration.toMillis());
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      throw new IllegalStateException(e);
    }
  }

  private double paymentsCompleted() {
    return meterRegistry.find("payments").counters().stream().mapToDouble(Counter::count).sum();
  }

  private long bankRequestsTimed() {
    return meterRegistry.find("bank.requests").timers().stream().mapToLong(Timer::count).sum();
  }

  private double paymentsCounted(String status, String declineReason, String currency) {
    Counter counter = meterRegistry.find("payments")
        .tags("status", status, "decline_reason", declineReason, "currency", currency)
        .counter();
    assertThat(counter).as("payments{%s, %s, %s}", status, declineReason, currency).isNotNull();
    return counter.count();
  }

  private PaymentGatewayService service(BankClient bank) {
    return service(bank, NOW);
  }

  private PaymentGatewayService service(BankClient bank, Instant now) {
    return new PaymentGatewayService(repository, bank, Clock.fixed(now, ZoneOffset.UTC),
        meterRegistry);
  }

  /** A payment whose request never finished, as after a crash while the bank was called. */
  private Payment inFlightSince(Instant createdAt) {
    Payment pending = Payment.pending(UUID.randomUUID(), "merchant-a", newKey(), request(),
        createdAt);
    assertThat(repository.insertPending(pending)).isTrue();
    return pending;
  }

  private BankClient authorizingBank() {
    return request -> {
      bankRequests.add(request);
      return BankResult.authorized(AUTHORIZATION_CODE);
    };
  }

  private static PostPaymentRequest request() {
    return new PostPaymentRequest(CARD_NUMBER, 4, 2027, "GBP", 1050L, CVV);
  }

  private static PostPaymentRequest requestExpiring(int month, int year) {
    return new PostPaymentRequest(CARD_NUMBER, month, year, "GBP", 1050L, CVV);
  }

  private static PostPaymentRequest requestForAmount(long amount) {
    return new PostPaymentRequest(CARD_NUMBER, 4, 2027, "GBP", amount, CVV);
  }

  private static void await(CountDownLatch latch) {
    try {
      if (!latch.await(30, TimeUnit.SECONDS)) {
        throw new IllegalStateException("Duplicates were not answered while the bank was called");
      }
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      throw new IllegalStateException(e);
    }
  }

  private static String newKey() {
    return UUID.randomUUID().toString();
  }

  /** A raw connection: never joins a transaction the service might have open on this thread. */
  private String statusFromAnotherConnection(String idempotencyKey) {
    try (Connection connection = dataSource.getConnection();
        PreparedStatement query = connection.prepareStatement(
            "select status from payments where idempotency_key = ?")) {
      query.setString(1, idempotencyKey);
      try (ResultSet result = query.executeQuery()) {
        return result.next() ? result.getString(1) : "not visible";
      }
    } catch (SQLException e) {
      throw new IllegalStateException(e);
    }
  }
}
