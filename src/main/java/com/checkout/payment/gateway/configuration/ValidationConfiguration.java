package com.checkout.payment.gateway.configuration;

import jakarta.validation.ConstraintViolation;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.validation.BindingResult;
import org.springframework.validation.beanvalidation.LocalValidatorFactoryBean;

@Configuration(proxyBeanMethods = false)
public class ValidationConfiguration {

  /**
   * Replaces Boot's validator so a binding error never holds the value it rejected: Spring prints
   * that value whenever it logs or formats the error, and a rejected value may be a card number or
   * CVV.
   */
  @Bean
  static LocalValidatorFactoryBean validator() {
    return new LocalValidatorFactoryBean() {
      @Override
      protected Object getRejectedValue(String field, ConstraintViolation<Object> violation,
          BindingResult bindingResult) {
        return "withheld";
      }
    };
  }
}
