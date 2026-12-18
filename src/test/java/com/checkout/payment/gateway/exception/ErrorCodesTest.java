package com.checkout.payment.gateway.exception;

import static org.assertj.core.api.Assertions.assertThat;

import com.checkout.payment.gateway.model.PostPaymentRequest;
import jakarta.validation.Validation;
import jakarta.validation.ValidatorFactory;
import jakarta.validation.metadata.BeanDescriptor;
import java.util.List;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;

class ErrorCodesTest {

  /** Without its own code, a rule would reach merchants as the catch-all {@code invalid}. */
  @Test
  void everyRuleOnAPaymentRequestHasItsOwnCode() {
    List<String> rules;
    try (ValidatorFactory factory = Validation.buildDefaultValidatorFactory()) {
      BeanDescriptor request =
          factory.getValidator().getConstraintsForClass(PostPaymentRequest.class);
      rules = Stream.concat(request.getConstraintDescriptors().stream(),
              request.getConstrainedProperties().stream()
                  .flatMap(property -> property.getConstraintDescriptors().stream()))
          .map(rule -> rule.getAnnotation().annotationType().getSimpleName())
          .distinct()
          .toList();
    }

    assertThat(rules).contains("SupportedCurrency", "Pattern");
    assertThat(CommonExceptionHandler.ERROR_CODES).containsKeys(rules.toArray(String[]::new));
  }
}
