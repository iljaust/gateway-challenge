package com.checkout.payment.gateway.configuration;

import com.checkout.payment.gateway.logging.LogContextFilter;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.security.autoconfigure.actuate.web.servlet.EndpointRequest;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.annotation.Order;
import org.springframework.http.HttpHeaders;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.core.userdetails.User;
import org.springframework.security.core.userdetails.UserDetailsService;
import org.springframework.security.crypto.factory.PasswordEncoderFactories;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.provisioning.InMemoryUserDetailsManager;
import org.springframework.security.web.AuthenticationEntryPoint;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.access.intercept.AuthorizationFilter;
import org.springframework.security.web.firewall.RequestRejectedHandler;
import org.springframework.web.servlet.HandlerExceptionResolver;

@Configuration
@EnableConfigurationProperties(MerchantCredentials.class)
public class SecurityConfiguration {

  private static final String REALM = "payment-gateway";

  /**
   * Management endpoints are served only on the management port, which is kept off the public
   * network; probes and scrapers carry no merchant credentials.
   */
  @Bean
  @Order(1)
  SecurityFilterChain managementSecurityFilterChain(HttpSecurity http) {
    return http
        .securityMatcher(EndpointRequest.toAnyEndpoint())
        .csrf(csrf -> csrf.disable())
        .sessionManagement(session -> session
            .sessionCreationPolicy(SessionCreationPolicy.STATELESS))
        .authorizeHttpRequests(requests -> requests.anyRequest().permitAll())
        .build();
  }

  /**
   * No CSRF tokens: there is no session or cookie, and a cross-site page cannot make a browser
   * send cached Basic credentials with a JSON body and an Idempotency-Key header (no CORS).
   */
  @Bean
  @Order(2)
  SecurityFilterChain securityFilterChain(HttpSecurity http,
      @Qualifier("handlerExceptionResolver") HandlerExceptionResolver exceptionResolver) {
    AuthenticationEntryPoint unauthorized = problemDetailsEntryPoint(exceptionResolver);
    return http
        .csrf(csrf -> csrf.disable())
        .sessionManagement(session -> session
            .sessionCreationPolicy(SessionCreationPolicy.STATELESS))
        .authorizeHttpRequests(requests -> requests
            .requestMatchers("/error").permitAll()
            .anyRequest().authenticated())
        .httpBasic(basic -> basic
            .realmName(REALM)
            .authenticationEntryPoint(unauthorized))
        .exceptionHandling(exceptions -> exceptions.authenticationEntryPoint(unauthorized))
        .addFilterAfter(new LogContextFilter(), AuthorizationFilter.class)
        .build();
  }

  /**
   * Passwords are compared against bcrypt hashes, in constant time. The plain text still sits in
   * the Spring environment and in {@link MerchantCredentials}.
   */
  @Bean
  UserDetailsService merchants(MerchantCredentials credentials) {
    PasswordEncoder encoder = PasswordEncoderFactories.createDelegatingPasswordEncoder();
    return new InMemoryUserDetailsManager(credentials.merchants().entrySet().stream()
        .map(merchant -> User.withUsername(merchant.getKey())
            .password(encoder.encode(merchant.getValue()))
            .build())
        .toList());
  }

  /** The firewall's refusals are Problem Details like other errors, not an empty 400. */
  @Bean
  RequestRejectedHandler requestRejectedHandler(
      @Qualifier("handlerExceptionResolver") HandlerExceptionResolver exceptionResolver) {
    return (request, response, exception) ->
        exceptionResolver.resolveException(request, response, null, exception);
  }

  /** Keeps the Basic challenge; the body is a Problem Details like other errors. */
  private static AuthenticationEntryPoint problemDetailsEntryPoint(
      HandlerExceptionResolver exceptionResolver) {
    return (request, response, exception) -> {
      response.setHeader(HttpHeaders.WWW_AUTHENTICATE, "Basic realm=\"" + REALM + "\"");
      exceptionResolver.resolveException(request, response, null, exception);
    };
  }
}
