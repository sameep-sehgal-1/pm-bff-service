package com.pmbotservice.security;

import com.pmbotservice.config.ApiProperties;
import com.pmbotservice.context.CorrelationIdFilter;
import com.pmbotservice.web.ApiPaths;
import java.time.Duration;
import java.util.List;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.*;
import org.springframework.security.authentication.BadCredentialsException;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.web.server.ServerWebExchange;

@Component
@AuthenticationEnabled
@RequiredArgsConstructor
@Slf4j
public class RefreshCookies {
  public static final String CSRF_HEADER = "X-CSRF-Protection";
  private final SecurityProperties settings;
  private final ApiProperties api;

  // A non-simple header forces cross-origin browsers through the exact-origin CORS policy.
  public void requireCsrfHeader(ServerWebExchange exchange) {
    if (!List.of("1").equals(exchange.getRequest().getHeaders().get(CSRF_HEADER))) {
      throw new ResponseStatusException(
          HttpStatus.FORBIDDEN, "Missing or invalid CSRF protection header");
    }
  }

  public String read(ServerWebExchange exchange) {
    var cookies = exchange.getRequest().getCookies().get(settings.refresh().cookieName());
    if (cookies == null || cookies.size() != 1) throw new BadCredentialsException("Invalid cookie");
    return cookies.getFirst().getValue();
  }

  public void set(ServerWebExchange exchange, String token) {
    write(exchange, token, settings.refresh().lifetime());
  }

  public void clear(ServerWebExchange exchange) {
    write(exchange, "", Duration.ZERO);
    log.info(
        "Refresh cookie cleared correlation={}",
        (String) exchange.getAttribute(CorrelationIdFilter.CORRELATION_ID_ATTRIBUTE));
  }

  private void write(ServerWebExchange exchange, String value, Duration age) {
    String path =
        exchange.getRequest().getPath().contextPath().value() + api.fullPath(ApiPaths.REFRESH);
    exchange
        .getResponse()
        .addCookie(
            ResponseCookie.from(settings.refresh().cookieName(), value)
                .path(path.substring(0, path.lastIndexOf('/')))
                .secure(true)
                .httpOnly(true)
                .sameSite("Strict")
                .maxAge(age)
                .build());
  }
}
