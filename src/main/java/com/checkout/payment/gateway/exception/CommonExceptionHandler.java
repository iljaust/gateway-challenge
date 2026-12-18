package com.checkout.payment.gateway.exception;

import com.checkout.payment.gateway.validation.SupportedCurrency;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Positive;
import java.net.URI;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.stream.Collectors;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.AuthenticationException;
import org.springframework.security.web.firewall.RequestRejectedException;
import org.springframework.validation.FieldError;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.ControllerAdvice;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.context.request.WebRequest;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;
import org.springframework.web.servlet.mvc.method.annotation.ResponseEntityExceptionHandler;

/**
 * Extends Spring's handler, so Boot's own Problem Details handler steps aside and every error,
 * including Spring MVC's, is answered here.
 */
@ControllerAdvice
public class CommonExceptionHandler extends ResponseEntityExceptionHandler {

  static final URI PAYMENT_REJECTED = URI.create("/problems/payment-rejected");
  static final URI INVALID_IDEMPOTENCY_KEY = URI.create("/problems/invalid-idempotency-key");
  static final URI IDEMPOTENCY_KEY_REUSED = URI.create("/problems/idempotency-key-reused");
  static final URI PAYMENT_IN_PROGRESS = URI.create("/problems/payment-in-progress");
  static final String IN_PROGRESS_RETRY_AFTER_SECONDS = "2";

  /** Constraint names mapped to the codes merchants see. */
  static final Map<String, String> ERROR_CODES = Map.of(
      NotNull.class.getSimpleName(), "required",
      Pattern.class.getSimpleName(), "invalid_format",
      Min.class.getSimpleName(), "out_of_range",
      Max.class.getSimpleName(), "out_of_range",
      Positive.class.getSimpleName(), "out_of_range",
      SupportedCurrency.class.getSimpleName(), "unsupported");

  private static final Logger log = LoggerFactory.getLogger(CommonExceptionHandler.class);

  /**
   * The payment id is the only argument converted from the path, so a malformed one is not found,
   * like any other unknown id: not a bad request.
   */
  @ExceptionHandler({PaymentNotFoundException.class, MethodArgumentTypeMismatchException.class})
  public ProblemDetail handlePaymentNotFound() {
    ProblemDetail problem = ProblemDetail.forStatus(HttpStatus.NOT_FOUND);
    problem.setTitle("Payment not found");
    return problem;
  }

  @ExceptionHandler(InvalidIdempotencyKeyException.class)
  public ProblemDetail handleInvalidIdempotencyKey(InvalidIdempotencyKeyException ex) {
    ProblemDetail problem = ProblemDetail.forStatusAndDetail(HttpStatus.BAD_REQUEST,
        ex.getMessage());
    problem.setType(INVALID_IDEMPOTENCY_KEY);
    problem.setTitle("Invalid Idempotency-Key");
    return problem;
  }

  @ExceptionHandler(IdempotencyKeyReusedException.class)
  public ProblemDetail handleIdempotencyKeyReused(IdempotencyKeyReusedException ex) {
    ProblemDetail problem = ProblemDetail.forStatusAndDetail(HttpStatus.UNPROCESSABLE_CONTENT,
        "This Idempotency-Key was already used with a different payment request; the bank was "
            + "not contacted. Use a new key for a new payment.");
    problem.setType(IDEMPOTENCY_KEY_REUSED);
    problem.setTitle("Idempotency-Key reused");
    return problem;
  }

  /** Says nothing about the payment: neither its id nor its card. */
  @ExceptionHandler(PaymentInProgressException.class)
  public ResponseEntity<ProblemDetail> handlePaymentInProgress(PaymentInProgressException ex) {
    ProblemDetail problem = ProblemDetail.forStatusAndDetail(HttpStatus.CONFLICT,
        "The payment is still being processed; retry shortly.");
    problem.setType(PAYMENT_IN_PROGRESS);
    problem.setTitle("Payment in progress");
    return ResponseEntity.status(HttpStatus.CONFLICT)
        .header(HttpHeaders.RETRY_AFTER, IN_PROGRESS_RETRY_AFTER_SECONDS)
        .body(problem);
  }

  /** Its message quotes the refused part of the request, so it is not passed on. */
  @ExceptionHandler(RequestRejectedException.class)
  public ProblemDetail handleRequestRejected(RequestRejectedException ex) {
    return ProblemDetail.forStatusAndDetail(HttpStatus.BAD_REQUEST,
        "The request is not well formed.");
  }

  @ExceptionHandler(AuthenticationException.class)
  public ProblemDetail handleAuthenticationFailure(AuthenticationException ex) {
    return ProblemDetail.forStatusAndDetail(HttpStatus.UNAUTHORIZED,
        "Valid merchant credentials are required.");
  }

  /**
   * Logged here, not by the container, which would log it only after the request's merchant and
   * payment ids were cleared. Its message is not passed on: it can name the gateway's internals.
   */
  @ExceptionHandler(Exception.class)
  public ProblemDetail handleUnexpected(Exception ex) {
    log.error("Request failed", ex);
    return ProblemDetail.forStatus(HttpStatus.INTERNAL_SERVER_ERROR);
  }

  /** Rejected: every failed field is listed, by name, rule and a message, never by its value. */
  @Override
  protected ResponseEntity<Object> handleMethodArgumentNotValid(MethodArgumentNotValidException ex,
      HttpHeaders headers, HttpStatusCode status, WebRequest request) {
    ProblemDetail problem = rejected(ex.getBindingResult().getFieldErrors().stream()
        .map(CommonExceptionHandler::rejection)
        .toList());
    return handleExceptionInternal(ex, problem, headers, HttpStatus.UNPROCESSABLE_CONTENT,
        request);
  }

  @ExceptionHandler(CardExpiredException.class)
  public ProblemDetail handleCardExpired(CardExpiredException ex) {
    return rejected(List.of(new Rejection("expiry", "expired", "the card has expired")));
  }

  /** Logged by field and code only: a rejected value may be card data. */
  private static ProblemDetail rejected(List<Rejection> errors) {
    log.info("Payment rejected: {}", errors.stream()
        .map(error -> error.field() + " " + error.code())
        .collect(Collectors.joining(", ")));
    ProblemDetail problem = ProblemDetail.forStatusAndDetail(HttpStatus.UNPROCESSABLE_CONTENT,
        "The payment request breaks one or more rules; the bank was not contacted.");
    problem.setType(PAYMENT_REJECTED);
    problem.setTitle("Rejected");
    problem.setProperty("errors", errors);
    return problem;
  }

  private static Rejection rejection(FieldError error) {
    return new Rejection(snakeCase(error.getField()),
        ERROR_CODES.getOrDefault(error.getCode(), "invalid"), error.getDefaultMessage());
  }

  private static String snakeCase(String javaName) {
    return javaName.replaceAll("([A-Z])", "_$1").toLowerCase(Locale.ROOT);
  }

  record Rejection(String field, String code, String message) {
  }
}
