package com.pmbotservice.security;

import com.pmbotservice.datalayer.grpc.v1.UserAuthServiceGrpc;
import io.grpc.*;
import io.grpc.netty.shaded.io.grpc.netty.NettyChannelBuilder;
import io.grpc.stub.MetadataUtils;
import jakarta.annotation.PreDestroy;
import jakarta.validation.constraints.*;
import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.*;
import org.springframework.validation.annotation.Validated;

@Configuration
@AuthenticationEnabled
@EnableConfigurationProperties(DataLayerConfig.Settings.class)
class DataLayerConfig {
  private ManagedChannel channel;

  @Validated
  @ConfigurationProperties("datalayer.grpc")
  @AuthenticationEnabled
  record Settings(
      @NotBlank String host,
      @Min(1) @Max(65535) int port,
      String internalToken,
      @NotNull Duration timeout,
      @Positive int maxInboundBytes) {
    // Never let a secret appear in a binding validation error or generated toString.
    Settings {
      if (internalToken == null || !internalToken.matches("[!-~]+")) {
        throw new IllegalStateException(
            "DATALAYER_INTERNAL_TOKEN is required when auth is enabled");
      }
      if (timeout == null || timeout.toMillis() < 1) {
        throw new IllegalStateException("DataLayer RPC timeout must be positive");
      }
    }

    @Override
    public String toString() {
      return "DataLayerSettings[redacted]";
    }
  }

  @Bean
  UserAuthServiceGrpc.UserAuthServiceFutureStub userAuthStub(Settings settings) {
    channel =
        NettyChannelBuilder.forAddress(settings.host(), settings.port())
            .usePlaintext()
            .disableRetry()
            .maxInboundMessageSize(settings.maxInboundBytes())
            .build();
    var headers = new Metadata();
    headers.put(
        Metadata.Key.of("authorization", Metadata.ASCII_STRING_MARSHALLER),
        "Bearer " + settings.internalToken());
    return UserAuthServiceGrpc.newFutureStub(channel)
        .withInterceptors(MetadataUtils.newAttachHeadersInterceptor(headers));
  }

  @PreDestroy
  void close() {
    if (channel != null) channel.shutdownNow();
  }
}
