package com.pmbotservice.security;

import com.pmbotservice.web.dto.RefreshResponse;
import com.pmbotservice.web.dto.SigninRequest;
import com.pmbotservice.web.dto.SigninResponse;
import java.nio.charset.StandardCharsets;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.security.authentication.BadCredentialsException;
import org.springframework.stereotype.Service;
import reactor.core.publisher.Mono;

@AuthenticationEnabled
@Service
@RequiredArgsConstructor
@Slf4j
public class SigninService {
  private final DataLayerAuthClient dataLayer;
  private final Tokens tokens;

  private final Authenticator authenticator;

  public record Result(SigninResponse response, String refreshToken) {
    @Override
    public String toString() {
      return "SigninResult[redacted]";
    }
  }

  public Mono<Result> signIn(SigninRequest request) {
    // Preserve the existing byte limit even for multibyte passwords.
    if (request.password().getBytes(StandardCharsets.UTF_8).length > 72) {
      return Mono.error(new BadCredentialsException("Invalid credentials"));
    }
    return dataLayer
        .login(request)
        .map(
            user -> {
              var grant =
                  tokens.start(new Tokens.Identity(user.id(), user.username(), user.tenantId()));
              log.info("Sign-in successful user={} tenant={}", user.id(), user.tenantId());
              return new Result(
                  new SigninResponse(
                      user.username(),
                      user.tenantName(),
                      user.tenantId(),
                      grant.access().token(),
                      grant.access().expiresIn()),
                  grant.refreshToken());
            });
  }

  public Mono<RefreshResponse> refresh(String cookie) {
    return Mono.defer(
        () -> {
          var verified = tokens.verifyRefresh(cookie);
          return authenticator
              .checkMembership(verified.identity())
              .map(
                  identity -> {
                    var access = tokens.renew(verified);
                    log.info(
                        "Access renewed user={} tenant={}", identity.id(), identity.tenantId());
                    return new RefreshResponse(access.token(), access.expiresIn());
                  });
        });
  }
}
