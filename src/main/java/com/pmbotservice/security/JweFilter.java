package com.pmbotservice.security;

import com.pmbotservice.common.ErrorCode;
import com.pmbotservice.context.*;
import com.pmbotservice.web.dto.ErrorResponse;
import java.util.*;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.*;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.authentication.BadCredentialsException;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.ReactiveSecurityContextHolder;
import org.springframework.web.server.*;
import reactor.core.publisher.Mono;
import reactor.core.scheduler.Schedulers;
import tools.jackson.databind.ObjectMapper;

@RequiredArgsConstructor
@Slf4j
class JweFilter implements WebFilter {
  private final SecurityProperties settings;
  private final Authenticator authenticator;
  private final ScopePolicy policy;
  private final ObjectMapper mapper;

  @Override
  public Mono<Void> filter(ServerWebExchange exchange, WebFilterChain chain) {
    String correlation = exchange.getAttribute(CorrelationIdFilter.CORRELATION_ID_ATTRIBUTE);
    return Mono.fromCallable(() -> authenticate(exchange.getRequest().getHeaders(), correlation))
        .subscribeOn(Schedulers.boundedElastic())
        .onErrorResume(error -> reject(exchange, correlation, error).then(Mono.empty()))
        .flatMap(
            context -> {
              exchange.getAttributes().put(RequestContext.class.getName(), context);
              var authentication =
                  UsernamePasswordAuthenticationToken.authenticated(
                      context.userId(), null, List.of());
              authentication.setDetails(context);
              log.debug(
                  "Authenticated user={} tenant={} correlation={}",
                  context.userId(),
                  context.tenantId(),
                  correlation);
              return chain
                  .filter(exchange)
                  .contextWrite(ReactiveSecurityContextHolder.withAuthentication(authentication));
            });
  }

  private RequestContext authenticate(HttpHeaders headers, String correlation) {
    List<String> values = headers.get(settings.header());
    String prefix = settings.prefix() + " ";
    if (values == null
        || values.size() != 1
        || !values.getFirst().regionMatches(true, 0, prefix, 0, prefix.length())) {
      throw new BadCredentialsException("Missing credentials");
    }
    var identity = authenticator.verify(values.getFirst().substring(prefix.length()));
    var member = authenticator.authenticate(identity);
    policy.authorize(member, headers);
    return new RequestContext(
        member.getTenantId().toString(), null, identity.id().toString(), correlation, null);
  }

  private Mono<Void> reject(ServerWebExchange exchange, String id, Throwable error) {
    HttpStatus status;
    ErrorCode code;
    if (error instanceof BadCredentialsException) {
      status = HttpStatus.UNAUTHORIZED;
      code = ErrorCode.UNAUTHORIZED;
      exchange.getResponse().getHeaders().set(HttpHeaders.WWW_AUTHENTICATE, settings.prefix());
    } else if (error instanceof AccessDeniedException) {
      status = HttpStatus.FORBIDDEN;
      code = ErrorCode.FORBIDDEN;
    } else {
      log.error(
          "Authentication unavailable correlation={} type={}",
          id,
          error.getClass().getSimpleName());
      status = HttpStatus.SERVICE_UNAVAILABLE;
      code = ErrorCode.DATABASE_UNAVAILABLE;
    }
    log.warn("Authentication rejected correlation={} category={}", id, code);
    var response = exchange.getResponse();
    response.setStatusCode(status);
    response.getHeaders().setContentType(MediaType.APPLICATION_JSON);
    byte[] json = mapper.writeValueAsBytes(ErrorResponse.of(code, status.getReasonPhrase(), id));
    return response.writeWith(Mono.just(response.bufferFactory().wrap(json)));
  }
}
