package com.pmbotservice.web.controller;

import com.pmbotservice.datalayer.grpc.v1.*;
import io.grpc.*;
import io.grpc.stub.StreamObserver;
import java.io.IOException;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;

final class FakeDataLayer extends UserAuthServiceGrpc.UserAuthServiceImplBase {
  final String token = UUID.randomUUID().toString();
  final AtomicInteger logins = new AtomicInteger();
  final AtomicInteger lookups = new AtomicInteger();
  private volatile String password;
  private volatile String expectedUserId;
  volatile UserDetailsResponse current;
  volatile Status lookupError;
  volatile Status loginError;

  Server start() throws IOException {
    ServerInterceptor credentials =
        new ServerInterceptor() {
          @Override
          public <Req, Resp> ServerCall.Listener<Req> interceptCall(
              ServerCall<Req, Resp> call, Metadata headers, ServerCallHandler<Req, Resp> next) {
            String value =
                headers.get(Metadata.Key.of("authorization", Metadata.ASCII_STRING_MARSHALLER));
            if (!("Bearer " + token).equals(value) || Context.current().getDeadline() == null) {
              call.close(Status.PERMISSION_DENIED, new Metadata());
              return new ServerCall.Listener<>() {};
            }
            return next.startCall(call, headers);
          }
        };
    return io.grpc.netty.shaded.io.grpc.netty.NettyServerBuilder.forAddress(
            new java.net.InetSocketAddress("127.0.0.1", 0))
        .addService(ServerInterceptors.intercept(this, credentials))
        .build()
        .start();
  }

  void reset(String username, String password, String tenant) {
    this.password = password;
    expectedUserId = UUID.randomUUID().toString();
    current =
        UserDetailsResponse.newBuilder()
            .setUserId(expectedUserId)
            .setUsername(username)
            .setTenantId(tenant)
            .setTenantName("Test bank")
            .setStatus("ACTIVE")
            .setCreatedAt(com.google.protobuf.Timestamp.newBuilder().setSeconds(1700000000))
            .build();
    loginError = lookupError = null;
    logins.set(0);
    lookups.set(0);
  }

  @Override
  public void login(LoginRequest request, StreamObserver<LoginResponse> observer) {
    logins.incrementAndGet();
    var user = current;
    if (loginError != null) {
      observer.onError(loginError.asRuntimeException());
    } else if (!user.getUsername().equalsIgnoreCase(request.getUsername())
        || !password.equals(request.getPassword())
        || !"ACTIVE".equals(user.getStatus())) {
      observer.onError(
          Status.UNAUTHENTICATED.withDescription("Invalid credentials").asRuntimeException());
    } else {
      observer.onNext(
          LoginResponse.newBuilder()
              .setUserId(user.getUserId())
              .setUsername(user.getUsername())
              .setTenantId(user.getTenantId())
              .setTenantName(user.getTenantName())
              .build());
      observer.onCompleted();
    }
  }

  @Override
  public void getDetailsByUserId(
      GetDetailsByUserIdRequest request, StreamObserver<UserDetailsResponse> observer) {
    lookups.incrementAndGet();
    if (lookupError != null) observer.onError(lookupError.asRuntimeException());
    else if (!request.getUserId().equals(expectedUserId))
      observer.onError(Status.NOT_FOUND.asRuntimeException());
    else {
      observer.onNext(current);
      observer.onCompleted();
    }
  }
}
