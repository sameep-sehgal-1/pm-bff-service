package com.pmbotservice.security;

import lombok.RequiredArgsConstructor;
import org.springframework.security.authentication.BadCredentialsException;
import org.springframework.stereotype.Service;
import reactor.core.publisher.Mono;

@AuthenticationEnabled
@Service
@RequiredArgsConstructor
class Authenticator {
  private final Tokens tokens;
  private final DataLayerAuthClient dataLayer;

  Mono<Tokens.Identity> authenticate(String compact) {
    return checkMembership(tokens.verify(compact));
  }

  Mono<Tokens.Identity> checkMembership(Tokens.Identity identity) {
    return dataLayer
        .lookup(identity.id())
        .filter(
            user ->
                identity.id().equals(user.id())
                    && identity.username().equals(user.username())
                    && identity.tenantId().equals(user.tenantId()))
        .switchIfEmpty(Mono.error(new BadCredentialsException("Invalid membership")))
        .map(user -> identity);
  }
}
