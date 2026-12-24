package com.pmbotservice.security;

import static org.assertj.core.api.Assertions.*;

import java.security.SecureRandom;
import java.time.*;
import java.util.*;
import org.junit.jupiter.api.Test;
import org.springframework.security.authentication.BadCredentialsException;

class TokensTest {
  private final Instant now = Instant.now().truncatedTo(java.time.temporal.ChronoUnit.SECONDS);
  private final String refreshKey = randomKey();
  private final Tokens.Identity identity =
      new Tokens.Identity(UUID.randomUUID(), "alice", UUID.randomUUID());

  private String randomKey() {
    byte[] key = new byte[32];
    new SecureRandom().nextBytes(key);
    return Base64.getEncoder().encodeToString(key);
  }

  @Test
  void refreshSurvivesAccessExpiryButCannotExtendTheOriginalDeadline() {
    String key = randomKey();
    var initial = tokens(now, key, "issuer");
    var grant = initial.start(identity);
    assertThat(grant.access().expiresIn()).isEqualTo(60);
    assertThatThrownBy(() -> initial.verify(grant.refreshToken()))
        .isInstanceOf(BadCredentialsException.class);
    assertThatThrownBy(() -> initial.verifyRefresh(grant.access().token()))
        .isInstanceOf(BadCredentialsException.class);
    var later = tokens(now.plusSeconds(60), key, "issuer");
    assertThatThrownBy(() -> later.verify(grant.access().token()))
        .isInstanceOf(BadCredentialsException.class);
    var verified = later.verifyRefresh(grant.refreshToken());
    var renewed = later.renew(verified);
    assertThat(later.verify(renewed.token())).isEqualTo(identity);
    assertThat(renewed.expiresIn()).isEqualTo(60);
    var end = now.plus(Duration.ofHours(8));
    var last = tokens(end.minusSeconds(1), key, "issuer").renew(verified);
    assertThat(last.expiresIn()).isEqualTo(1);
    var expired = tokens(end, key, "issuer");
    assertThatThrownBy(() -> expired.verifyRefresh(grant.refreshToken()))
        .isInstanceOf(BadCredentialsException.class);
    assertThatThrownBy(() -> expired.verify(last.token()))
        .isInstanceOf(BadCredentialsException.class);
    assertThatThrownBy(() -> expired.renew(verified)).isInstanceOf(BadCredentialsException.class);
    assertThatThrownBy(() -> tokens(now, refreshKey, "issuer"))
        .isInstanceOf(IllegalStateException.class);
  }

  private final UUID user = UUID.randomUUID(), tenant = UUID.randomUUID();

  @Test
  void verifiesIdentityIntegrityIssuerAndExpiry() {
    byte[] bytes = new byte[32];
    new SecureRandom().nextBytes(bytes);
    String key = Base64.getEncoder().encodeToString(bytes);
    Tokens tokens = tokens(now, key, "issuer");
    String compact = tokens.start(new Tokens.Identity(user, "alice", tenant)).access().token();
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
            new SecurityProperties.Refresh(
                Duration.ofHours(8), "refresh", refreshKey, "refresh_token")),
        Clock.fixed(time, ZoneOffset.UTC));
  }
}
