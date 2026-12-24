package com.pmbotservice.security;

import com.nimbusds.jose.*;
import com.nimbusds.jose.crypto.*;
import com.nimbusds.jwt.*;
import java.time.*;
import java.time.temporal.ChronoUnit;
import java.util.*;
import javax.crypto.spec.SecretKeySpec;
import org.springframework.security.authentication.BadCredentialsException;
import org.springframework.stereotype.Component;

@AuthenticationEnabled
@Component
public class Tokens {
  private final SecurityProperties settings;
  private final Clock clock;
  private final Profile access;
  private final Profile refresh;

  private record Profile(String purpose, String audience, Duration lifetime, SecretKeySpec key) {}

  private final JWEHeader header;

  Tokens(SecurityProperties settings, Clock clock) {
    this.settings = settings;
    this.clock = clock;
    if (!"dir".equals(settings.algorithm()) || !"A256GCM".equals(settings.encryption())) {
      throw new IllegalStateException("Require dir and A256GCM");
    }
    var config = settings.refresh();
    access = profile("ACCESS", settings.audience(), settings.lifetime(), settings.key());
    refresh = profile("REFRESH", config.audience(), config.lifetime(), config.key());
    if (access.key().equals(refresh.key())
        || access.audience().equals(refresh.audience())
        || access.lifetime().compareTo(refresh.lifetime()) >= 0) {
      throw new IllegalStateException(
          "Use separate keys and audiences and a longer refresh lifetime");
    }
    header =
        new JWEHeader.Builder(JWEAlgorithm.DIR, EncryptionMethod.A256GCM)
            .type(JOSEObjectType.JWT)
            .build();
  }

  private static Profile profile(
      String purpose, String audience, Duration lifetime, String encoded) {
    if (lifetime.toSeconds() < 1 || lifetime.getNano() != 0) {
      throw new IllegalStateException("Require a positive whole-second " + purpose + " lifetime");
    }
    byte[] bytes;
    try {
      bytes = Base64.getDecoder().decode(Objects.requireNonNull(encoded));
    } catch (RuntimeException invalid) {
      throw new IllegalStateException("Missing or invalid Base64 " + purpose + " JWE key");
    }
    if (bytes.length != 32) throw new IllegalStateException("Require a 256-bit JWE key");
    var key = new SecretKeySpec(bytes, "AES");
    Arrays.fill(bytes, (byte) 0);
    return new Profile(purpose, audience, lifetime, key);
  }

  Grant start(Identity identity) {
    Instant now = clock.instant().truncatedTo(ChronoUnit.SECONDS);
    Instant limit = now.plus(refresh.lifetime());
    return new Grant(access(identity, now, limit), issue(identity, refresh, now, limit));
  }

  Access renew(Verified verified) {
    return access(
        verified.identity(), clock.instant().truncatedTo(ChronoUnit.SECONDS), verified.expires());
  }

  private Access access(Identity identity, Instant now, Instant limit) {
    Instant expires = now.plus(access.lifetime());
    if (expires.isAfter(limit)) expires = limit;
    if (!expires.isAfter(now)) throw new BadCredentialsException("Expired refresh token");
    return new Access(
        issue(identity, access, now, expires), Duration.between(now, expires).toSeconds());
  }

  private String issue(Identity identity, Profile profile, Instant now, Instant expires) {
    JWTClaimsSet claims =
        new JWTClaimsSet.Builder()
            .issuer(settings.issuer())
            .audience(profile.audience())
            .claim("token_type", profile.purpose())
            .subject(identity.id().toString())
            .claim("username", identity.username())
            .claim("tenant_id", identity.tenantId().toString())
            .jwtID(UUID.randomUUID().toString())
            .issueTime(Date.from(now))
            .expirationTime(Date.from(expires))
            .build();
    try {
      EncryptedJWT jwt = new EncryptedJWT(header, claims);
      jwt.encrypt(new DirectEncrypter(profile.key()));
      return jwt.serialize();
    } catch (JOSEException failure) {
      throw new IllegalStateException("Token issuance failed");
    }
  }

  Identity verify(String compact) {
    return verify(compact, access).identity();
  }

  Verified verifyRefresh(String compact) {
    return verify(compact, refresh);
  }

  private Verified verify(String compact, Profile profile) {
    try {
      if (compact.length() > 4096
          || !compact.matches(
              "[A-Za-z0-9_-]+[.][.][A-Za-z0-9_-]{16}[.][A-Za-z0-9_-]+[.][A-Za-z0-9_-]{22}")) {
        throw new IllegalArgumentException();
      }
      EncryptedJWT jwt = EncryptedJWT.parse(compact);
      if (!header.toJSONObject().equals(jwt.getHeader().toJSONObject())
          || !Base64.getUrlEncoder()
              .withoutPadding()
              .encodeToString(jwt.getAuthTag().decode())
              .equals(jwt.getAuthTag().toString())) throw new IllegalArgumentException();
      jwt.decrypt(new DirectDecrypter(profile.key()));
      JWTClaimsSet claims = jwt.getJWTClaimsSet();
      Instant now = clock.instant();
      Instant issued = claims.getIssueTime().toInstant();
      Instant expires = claims.getExpirationTime().toInstant();
      String name = claims.getStringClaim("username");
      if (!settings.issuer().equals(claims.getIssuer())
          || !List.of(profile.audience()).equals(claims.getAudience())
          || !profile.purpose().equals(claims.getStringClaim("token_type"))
          || issued.isAfter(now)
          || !expires.isAfter(now)
          || expires.isAfter(issued.plus(profile.lifetime()))
          || name.isBlank()
          || claims.getJWTID().isBlank()
          || claims.getNotBeforeTime() != null) {
        throw new IllegalArgumentException();
      }
      return new Verified(
          new Identity(
              UUID.fromString(claims.getSubject()),
              name,
              UUID.fromString(claims.getStringClaim("tenant_id"))),
          expires);
    } catch (Exception invalid) {
      throw new BadCredentialsException("Invalid credentials");
    }
  }

  record Verified(Identity identity, Instant expires) {}

  record Access(String token, long expiresIn) {
    @Override
    public String toString() {
      return "Access[redacted]";
    }
  }

  record Grant(Access access, String refreshToken) {
    @Override
    public String toString() {
      return "Grant[redacted]";
    }
  }

  record Identity(UUID id, String username, UUID tenantId) {}
}
