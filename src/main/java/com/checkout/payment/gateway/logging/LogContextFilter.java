package com.checkout.payment.gateway.logging;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import org.springframework.security.authentication.AnonymousAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.filter.OncePerRequestFilter;

/**
 * Runs once the merchant is authorized, so a request's later lines name its merchant (the
 * principal's name), and clears the request's context afterwards, as the thread serves others.
 */
public class LogContextFilter extends OncePerRequestFilter {

  @Override
  protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response,
      FilterChain chain) throws ServletException, IOException {
    Authentication merchant = SecurityContextHolder.getContext().getAuthentication();
    // The error page is open to anyone, and Spring authenticates such requests as anonymous.
    if (merchant != null && merchant.isAuthenticated()
        && !(merchant instanceof AnonymousAuthenticationToken)) {
      LogContext.merchantId(merchant.getName());
    }
    try {
      chain.doFilter(request, response);
    } finally {
      LogContext.clear();
    }
  }
}
