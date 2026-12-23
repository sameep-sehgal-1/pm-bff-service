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
  private final SecretKeySpec key;
  private final JWEHeader header;

  Tokens(SecurityProperties settings, Clock clock) {
    this.settings = settings;
    this.clock = clock;
    if (!"dir".equals(settings.algorithm())
        || !"A256GCM".equals(settings.encryption())
        || settings.lifetime().toSeconds() < 1
        || settings.lifetime().getNano() != 0) {
      throw new IllegalStateException("Require dir, A256GCM and positive whole-second lifetime");
    }
    byte[] bytes;
    try {
      bytes = Base64.getDecoder().decode(Objects.requireNonNull(settings.key()));
    } catch (RuntimeException invalid) {
      throw new IllegalStateException("Missing or invalid Base64 JWE key");
    }
    if (bytes.length != 32) throw new IllegalStateException("Require a 256-bit JWE key");
    key = new SecretKeySpec(bytes, "AES");
    Arrays.fill(bytes, (byte) 0);
    header =
        new JWEHeader.Builder(JWEAlgorithm.DIR, EncryptionMethod.A256GCM)
            .type(JOSEObjectType.JWT)
            .build();
  }

  String issue(UUID id, String username, UUID tenantId) {
    Instant now = clock.instant().truncatedTo(ChronoUnit.SECONDS);
    JWTClaimsSet claims =
        new JWTClaimsSet.Builder()
            .issuer(settings.issuer())
            .audience(settings.audience())
            .subject(id.toString())
            .claim("username", username)
            .claim("tenant_id", tenantId.toString())
            .jwtID(UUID.randomUUID().toString())
            .issueTime(Date.from(now))
            .expirationTime(Date.from(now.plus(settings.lifetime())))
            .build();
    try {
      EncryptedJWT jwt = new EncryptedJWT(header, claims);
      jwt.encrypt(new DirectEncrypter(key));
      return jwt.serialize();
    } catch (JOSEException failure) {
      throw new IllegalStateException("Token issuance failed");
    }
  }

  Identity verify(String compact) {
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
      jwt.decrypt(new DirectDecrypter(key));
      JWTClaimsSet claims = jwt.getJWTClaimsSet();
      Instant now = clock.instant();
      Instant issued = claims.getIssueTime().toInstant();
      Instant expires = claims.getExpirationTime().toInstant();
      String name = claims.getStringClaim("username");
      if (!settings.issuer().equals(claims.getIssuer())
          || !List.of(settings.audience()).equals(claims.getAudience())
          || issued.isAfter(now)
          || !expires.isAfter(now)
          || expires.isAfter(issued.plus(settings.lifetime()))
          || name.isBlank()
          || claims.getJWTID().isBlank()
          || claims.getNotBeforeTime() != null) {
        throw new IllegalArgumentException();
      }
      return new Identity(
          UUID.fromString(claims.getSubject()),
          name,
          UUID.fromString(claims.getStringClaim("tenant_id")));
    } catch (Exception invalid) {
      throw new BadCredentialsException("Invalid credentials");
    }
  }

  record Identity(UUID id, String username, UUID tenantId) {}
}
