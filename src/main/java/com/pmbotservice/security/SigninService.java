package com.pmbotservice.security;

import com.pmbotservice.web.dto.SigninRequest;
import com.pmbotservice.web.dto.SigninResponse;
import java.nio.charset.StandardCharsets;
import java.util.Locale;
import java.util.UUID;
import lombok.extern.slf4j.Slf4j;
import org.springframework.security.authentication.BadCredentialsException;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;

@AuthenticationEnabled
@Service
@Slf4j
public class SigninService {
  private final Accounts accounts;
  private final PasswordEncoder encoder;
  private final Tokens tokens;
  private final String dummyHash;

  SigninService(Accounts accounts, PasswordEncoder encoder, Tokens tokens) {
    this.accounts = accounts;
    this.encoder = encoder;
    this.tokens = tokens;
    // Unknown and inactive users incur the same BCrypt work as a wrong password.
    this.dummyHash = encoder.encode(UUID.randomUUID().toString());
  }

  public SigninResponse signIn(SigninRequest request) {
    if (request.password().getBytes(StandardCharsets.UTF_8).length > 72) {
      throw new BadCredentialsException("Invalid credentials");
    }
    var candidates = accounts.credentials(request.username().toLowerCase(Locale.ROOT));
    if (candidates.isEmpty()) {
      encoder.matches(request.password(), dummyHash);
    }
    // Usernames are unique only within a tenant. Never choose a tenant by row order.
    Accounts.Credentials user = null;
    for (var candidate : candidates) {
      if (encoder.matches(request.password(), candidate.getPasswordHash())) {
        if (user != null) {
          throw new BadCredentialsException("Invalid credentials");
        }
        user = candidate;
      }
    }
    if (user == null) {
      throw new BadCredentialsException("Invalid credentials");
    }
    String token = tokens.issue(user.getUserId(), user.getUsername(), user.getTenantId());
    log.info("Sign-in successful user={} tenant={}", user.getUserId(), user.getTenantId());
    return new SigninResponse(user.getUsername(), user.getTenantName(), user.getTenantId(), token);
  }
}
