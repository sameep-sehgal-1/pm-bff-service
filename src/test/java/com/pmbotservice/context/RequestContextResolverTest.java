package com.pmbotservice.context;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.mock.http.server.reactive.MockServerHttpRequest;
import org.springframework.mock.web.server.MockServerWebExchange;

class RequestContextResolverTest {
  @ParameterizedTest
  @ValueSource(strings = {"off", "0", "yes", "", "invalid"})
  void rejectsAmbiguousSecurityModes(String mode) {
    org.assertj.core.api.Assertions.assertThatThrownBy(() -> new RequestContextResolver(mode))
        .isInstanceOf(IllegalArgumentException.class);
  }

  @ParameterizedTest
  @NullSource
  @ValueSource(strings = {"", "   ", "org-123", "another-org"})
  void forwardsOnlyNonblankOrganizationWithoutChangingIdentity(String org) {
    var request = MockServerHttpRequest.get("/").header("organization", "ignored");
    if (org != null) request.header("X-Org-Id", org);
    var exchange = MockServerWebExchange.from(request.build());
    var principal = new RequestContext("tenant", null, "user", "correlation", null);
    exchange.getAttributes().put(RequestContext.class.getName(), principal);
    var context = new RequestContextResolver("true").resolve(exchange);
    String expected = org == null || org.isBlank() ? null : org;
    assertThat(context)
        .isEqualTo(new RequestContext("tenant", expected, "user", "correlation", null));
  }
}
