package com.pmbotservice.security;

import com.google.common.util.concurrent.*;
import com.pmbotservice.datalayer.grpc.v1.*;
import com.pmbotservice.web.dto.SigninRequest;
import io.grpc.Status;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.function.Supplier;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.security.authentication.BadCredentialsException;
import org.springframework.stereotype.Component;
import reactor.core.publisher.Mono;

@Component
@AuthenticationEnabled
@RequiredArgsConstructor
@Slf4j
class DataLayerAuthClient {
  private final UserAuthServiceGrpc.UserAuthServiceFutureStub stub;
  private final DataLayerConfig.Settings settings;

  record User(UUID id, String username, UUID tenantId, String tenantName) {}

  Mono<User> login(SigninRequest request) {
    return call(
            "Login",
            () ->
                timed()
                    .login(
                        LoginRequest.newBuilder()
                            .setUsername(request.username())
                            .setPassword(request.password())
                            .build()))
        .map(
            reply -> {
              if (reply.getTenantName().isBlank()
                  || !request.username().equalsIgnoreCase(reply.getUsername())) {
                throw new DataLayerUnavailable();
              }
              return user(
                  reply.getUserId(),
                  reply.getUsername(),
                  reply.getTenantId(),
                  reply.getTenantName());
            });
  }

  Mono<User> lookup(UUID userId) {
    return call(
            "GetDetailsByUserId",
            () ->
                timed()
                    .getDetailsByUserId(
                        GetDetailsByUserIdRequest.newBuilder()
                            .setUserId(userId.toString())
                            .build()))
        .map(
            reply -> {
              if (reply.getStatus().isBlank()) {
                throw new DataLayerUnavailable();
              }
              if (!"ACTIVE".equals(reply.getStatus())) {
                throw new BadCredentialsException("Inactive membership");
              }
              return user(
                  reply.getUserId(),
                  reply.getUsername(),
                  reply.getTenantId(),
                  reply.getTenantName());
            });
  }

  private User user(String id, String name, String tenantId, String tenantName) {
    try {
      UUID user = UUID.fromString(id);
      UUID tenant = UUID.fromString(tenantId);
      if (!user.toString().equalsIgnoreCase(id)
          || !tenant.toString().equalsIgnoreCase(tenantId)
          || name.isBlank()) throw new DataLayerUnavailable();
      return new User(user, name, tenant, tenantName);
    } catch (IllegalArgumentException invalid) {
      throw new DataLayerUnavailable();
    }
  }

  private UserAuthServiceGrpc.UserAuthServiceFutureStub timed() {
    return stub.withDeadlineAfter(settings.timeout().toMillis(), TimeUnit.MILLISECONDS);
  }

  private <T> Mono<T> call(String method, Supplier<ListenableFuture<T>> start) {
    return Mono.<T>create(
            sink -> {
              var future = start.get();
              sink.onCancel(() -> future.cancel(true));
              Futures.addCallback(
                  future,
                  new FutureCallback<T>() {
                    @Override
                    public void onSuccess(T reply) {
                      if (reply == null) sink.error(new DataLayerUnavailable());
                      else sink.success(reply);
                    }

                    @Override
                    public void onFailure(Throwable error) {
                      sink.error(error);
                    }
                  },
                  MoreExecutors.directExecutor());
            })
        .onErrorMap(
            error -> {
              Status status = Status.fromThrowable(error);
              boolean login = "Login".equals(method);
              if ((!login && status.getCode() == Status.Code.NOT_FOUND)
                  || (login
                      && status.getCode() == Status.Code.UNAUTHENTICATED
                      && "Invalid credentials".equalsIgnoreCase(status.getDescription()))) {
                return new BadCredentialsException("Invalid credentials");
              }
              log.error("DataLayer RPC failed method={} status={}", method, status.getCode());
              return new DataLayerUnavailable();
            });
  }
}
