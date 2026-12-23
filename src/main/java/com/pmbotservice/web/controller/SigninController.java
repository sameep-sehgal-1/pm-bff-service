package com.pmbotservice.web.controller;

import com.pmbotservice.security.SigninService;
import com.pmbotservice.web.ApiPaths;
import com.pmbotservice.web.dto.*;
import io.swagger.v3.oas.annotations.Operation;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.*;
import reactor.core.publisher.Mono;
import reactor.core.scheduler.Schedulers;

@com.pmbotservice.security.AuthenticationEnabled
@RestController
@io.swagger.v3.oas.annotations.tags.Tag(name = "Authentication")
@RequiredArgsConstructor
public class SigninController {
  private final SigninService signin;

  @PostMapping(ApiPaths.SIGNIN)
  @ResponseStatus(HttpStatus.OK)
  @Operation(summary = "Sign in with username and password")
  public Mono<SigninResponse> signIn(@Valid @RequestBody SigninRequest request) {
    return Mono.fromCallable(() -> signin.signIn(request)).subscribeOn(Schedulers.boundedElastic());
  }
}
