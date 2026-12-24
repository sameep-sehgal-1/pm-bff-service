package com.pmbotservice.web.controller;

import com.pmbotservice.security.AuthenticationEnabled;
import com.pmbotservice.security.RefreshCookies;
import com.pmbotservice.security.SigninService;
import com.pmbotservice.web.ApiPaths;
import com.pmbotservice.web.dto.*;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.enums.ParameterIn;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.*;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ServerWebExchange;
import reactor.core.publisher.Mono;

@AuthenticationEnabled
@RestController
@Tag(name = "Authentication")
@RequiredArgsConstructor
public class SigninController {
  private final SigninService signin;
  private final RefreshCookies cookies;

  @PostMapping(value = ApiPaths.SIGNIN, consumes = MediaType.APPLICATION_JSON_VALUE)
  @Operation(summary = "Sign in and set the HttpOnly refresh cookie")
  public Mono<SigninResponse> signIn(
      @Valid @RequestBody SigninRequest request, ServerWebExchange exchange) {
    return signin
        .signIn(request)
        .map(
            result -> {
              cookies.set(exchange, result.refreshToken());
              return result.response();
            });
  }

  @PostMapping(ApiPaths.REFRESH)
  @Operation(summary = "Obtain a new access JWE using the refresh cookie")
  @Parameter(
      in = ParameterIn.HEADER,
      name = RefreshCookies.CSRF_HEADER,
      required = true,
      example = "1")
  public Mono<RefreshResponse> refresh(ServerWebExchange exchange) {
    cookies.requireCsrfHeader(exchange);
    return signin.refresh(cookies.read(exchange));
  }

  @PostMapping(ApiPaths.LOGOUT)
  @ResponseStatus(HttpStatus.NO_CONTENT)
  @Operation(summary = "Clear this browser's refresh cookie")
  @Parameter(
      in = ParameterIn.HEADER,
      name = RefreshCookies.CSRF_HEADER,
      required = true,
      example = "1")
  public void logout(ServerWebExchange exchange) {
    cookies.requireCsrfHeader(exchange);
    cookies.clear(exchange);
  }
}
