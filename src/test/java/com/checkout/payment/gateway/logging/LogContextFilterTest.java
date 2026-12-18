package com.checkout.payment.gateway.logging;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.slf4j.MDC;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.security.authentication.AnonymousAuthenticationToken;
import org.springframework.security.authentication.TestingAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.authority.AuthorityUtils;
import org.springframework.security.core.context.SecurityContextHolder;

class LogContextFilterTest {

  private final List<String> merchantIdsSeen = new ArrayList<>();

  @AfterEach
  void clearSecurityContext() {
    SecurityContextHolder.clearContext();
  }

  @Test
  void anAuthenticatedMerchantNamesTheRequestsLines() throws Exception {
    filterAs(new TestingAuthenticationToken("merchant-a", null, "ROLE_MERCHANT"));

    assertThat(merchantIdsSeen).containsExactly("merchant-a");
    assertThat(MDC.get(LogContext.MERCHANT_ID)).isNull();
  }

  @Test
  void anAnonymousRequestNamesNoMerchant() throws Exception {
    filterAs(new AnonymousAuthenticationToken("key", "anonymousUser",
        AuthorityUtils.createAuthorityList("ROLE_ANONYMOUS")));

    assertThat(merchantIdsSeen).containsExactly((String) null);
  }

  private void filterAs(Authentication authentication) throws Exception {
    SecurityContextHolder.getContext().setAuthentication(authentication);
    new LogContextFilter().doFilter(new MockHttpServletRequest(), new MockHttpServletResponse(),
        (request, response) -> merchantIdsSeen.add(MDC.get(LogContext.MERCHANT_ID)));
  }
}
