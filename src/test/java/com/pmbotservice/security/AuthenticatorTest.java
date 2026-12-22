package com.pmbotservice.security;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

import java.util.*;
import org.junit.jupiter.api.Test;
import org.springframework.security.authentication.BadCredentialsException;

class AuthenticatorTest {
  @Test
  void requiresCurrentActiveMembership() {
    Accounts accounts = mock(Accounts.class);
    Authenticator auth = new Authenticator(mock(Tokens.class), accounts);
    var identity = new Tokens.Identity(UUID.randomUUID(), "alice", UUID.randomUUID());
    assertThatThrownBy(() -> auth.authenticate(identity))
        .isInstanceOf(BadCredentialsException.class);
    var member = mock(Accounts.Membership.class);
    when(accounts.membership(identity.id())).thenReturn(Optional.of(member));
    when(member.getUsername()).thenReturn("alice");
    when(member.getStatus()).thenReturn("ACTIVE");
    when(member.getTenantId()).thenReturn(identity.tenantId());
    when(member.getTenantStatus()).thenReturn("INACTIVE");
    assertThatThrownBy(() -> auth.authenticate(identity))
        .isInstanceOf(BadCredentialsException.class);
    when(member.getTenantStatus()).thenReturn("ACTIVE");
    assertThat(auth.authenticate(identity)).isSameAs(member);
    when(member.getTenantId()).thenReturn(UUID.randomUUID());
    assertThatThrownBy(() -> auth.authenticate(identity))
        .isInstanceOf(BadCredentialsException.class);
  }
}
