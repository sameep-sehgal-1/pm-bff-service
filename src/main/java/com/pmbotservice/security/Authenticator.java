package com.pmbotservice.security;

import lombok.RequiredArgsConstructor;
import org.springframework.security.authentication.BadCredentialsException;
import org.springframework.stereotype.Service;

@AuthenticationEnabled
@Service
@RequiredArgsConstructor
class Authenticator {
  private final Tokens tokens;
  private final Accounts accounts;

  Accounts.Membership authenticate(Tokens.Identity identity) {
    return accounts
        .membership(identity.id())
        .filter(m -> identity.username().equals(m.getUsername()))
        .filter(m -> identity.tenantId().equals(m.getTenantId()))
        .filter(m -> "ACTIVE".equals(m.getStatus()) && "ACTIVE".equals(m.getTenantStatus()))
        .orElseThrow(() -> new BadCredentialsException("Invalid credentials"));
  }

  Tokens.Identity verify(String token) {
    return tokens.verify(token);
  }
}
