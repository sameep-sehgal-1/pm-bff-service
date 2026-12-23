package com.pmbotservice.security;

import static org.assertj.core.api.Assertions.*;

import java.security.SecureRandom;
import java.time.*;
import java.util.*;
import org.junit.jupiter.api.Test;
import org.springframework.security.authentication.BadCredentialsException;

class TokensTest {
  private final Instant now = Instant.now();
  private final UUID user = UUID.randomUUID(), tenant = UUID.randomUUID();

  @Test
  void verifiesIdentityIntegrityIssuerAndExpiry() {
    byte[] bytes = new byte[32];
    new SecureRandom().nextBytes(bytes);
    String key = Base64.getEncoder().encodeToString(bytes);
    Tokens tokens = tokens(now, key, "issuer");
    String compact = tokens.issue(user, "alice", tenant);
    assertThat(compact.split("[.]")).hasSize(5);
    assertThat(tokens.verify(compact)).isEqualTo(new Tokens.Identity(user, "alice", tenant));
    for (Tokens other :
        List.of(
            tokens(now.plusSeconds(60), key, "issuer"),
            tokens(now.minusSeconds(5), key, "issuer"),
            tokens(now, key, "other"))) {
      assertThatThrownBy(() -> other.verify(compact)).isInstanceOf(BadCredentialsException.class);
    }
    int index = compact.lastIndexOf('.') + 1;
    String forged =
        compact.substring(0, index)
            + (compact.charAt(index) == 'a' ? 'b' : 'a')
            + compact.substring(index + 1);
    assertThatThrownBy(() -> tokens.verify(forged)).isInstanceOf(BadCredentialsException.class);
    assertThatThrownBy(() -> tokens(now, "", "issuer")).isInstanceOf(IllegalStateException.class);
  }

  private Tokens tokens(Instant time, String key, String issuer) {
    return new Tokens(
        new SecurityProperties(
            true,
            issuer,
            "aud",
            Duration.ofMinutes(1),
            "Authorization",
            "Bearer",
            "dir",
            "A256GCM",
            key,
            10),
        Clock.fixed(time, ZoneOffset.UTC));
  }
}
