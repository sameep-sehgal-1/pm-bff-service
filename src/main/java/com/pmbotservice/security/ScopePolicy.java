package com.pmbotservice.security;

import com.pmbotservice.context.RequestHeaders;
import java.util.List;
import org.springframework.http.HttpHeaders;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Component;

@AuthenticationEnabled
@Component
class ScopePolicy {

  void authorize(Tokens.Identity identity, HttpHeaders headers) {
    if (!List.of(identity.tenantId().toString()).equals(headers.get(RequestHeaders.TENANT_ID))) {
      throw new AccessDeniedException("Invalid scope");
    }
  }
}
