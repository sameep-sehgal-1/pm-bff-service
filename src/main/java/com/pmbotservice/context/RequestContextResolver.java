package com.pmbotservice.context;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.web.server.ServerWebExchange;

@Component
public class RequestContextResolver {
  private final boolean authenticationEnabled;

  public RequestContextResolver(@Value("${auth.enabled:true}") String enabled) {
    // Match the two conditional security chains exactly, including for environment overrides.
    if (!"true".equalsIgnoreCase(enabled) && !"false".equalsIgnoreCase(enabled)) {
      throw new IllegalArgumentException("auth.enabled must be true or false");
    }
    this.authenticationEnabled = Boolean.parseBoolean(enabled);
  }

  public RequestContext resolve(ServerWebExchange exchange) {
    RequestContext authenticated =
        authenticationEnabled
            ? exchange.getRequiredAttribute(RequestContext.class.getName())
            : localContext(exchange);
    // Caller-supplied metadata belongs only to the downstream chat request.
    String org = exchange.getRequest().getHeaders().getFirst(RequestHeaders.ORGANIZATION_ID);
    if (org == null || org.isBlank()) return authenticated;
    return new RequestContext(
        authenticated.tenantId(),
        org,
        authenticated.userId(),
        authenticated.correlationId(),
        authenticated.accessToken());
  }

  private RequestContext localContext(ServerWebExchange exchange) {
    var address = exchange.getRequest().getLocalAddress();
    if (address == null
        || address.getAddress() == null
        || !address.getAddress().isLoopbackAddress()) {
      throw new ResponseStatusException(HttpStatus.FORBIDDEN);
    }
    var tenants = exchange.getRequest().getHeaders().get(RequestHeaders.TENANT_ID);
    if (tenants == null
        || tenants.size() != 1
        || tenants.getFirst().isBlank()
        || tenants.getFirst().contains(",")) {
      throw new ResponseStatusException(
          HttpStatus.BAD_REQUEST, "A single tenant header is required");
    }
    return new RequestContext(
        tenants.getFirst(),
        null,
        RequestContext.UNKNOWN_USER,
        exchange.getAttribute(CorrelationIdFilter.CORRELATION_ID_ATTRIBUTE),
        null);
  }
}
