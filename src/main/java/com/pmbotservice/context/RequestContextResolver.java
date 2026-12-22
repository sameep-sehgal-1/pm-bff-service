package com.pmbotservice.context;

import org.springframework.stereotype.Component;
import org.springframework.web.server.ServerWebExchange;

@Component
public class RequestContextResolver {
  public RequestContext resolve(ServerWebExchange exchange) {
    RequestContext authenticated = exchange.getRequiredAttribute(RequestContext.class.getName());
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
}
