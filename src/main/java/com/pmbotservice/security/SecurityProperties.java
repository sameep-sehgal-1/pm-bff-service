package com.pmbotservice.security;

import jakarta.validation.constraints.*;
import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

@Validated
@ConfigurationProperties("auth")
public record SecurityProperties(
    @org.springframework.boot.context.properties.bind.DefaultValue("true") boolean enabled,
    @NotBlank @Size(max = 128) String issuer,
    @NotBlank @Size(max = 128) String audience,
    @NotNull Duration lifetime,
    @NotBlank @Pattern(regexp = "[A-Za-z0-9-]+") String header,
    @NotBlank @Pattern(regexp = "[A-Za-z0-9-]+") String prefix,
    @NotBlank String algorithm,
    @NotBlank String encryption,
    String key,
    @jakarta.validation.Valid @NotNull Refresh refresh) {

  public record Refresh(
      @NotNull Duration lifetime,
      @NotBlank @Size(max = 128) String audience,
      String key,
      @NotBlank @Pattern(regexp = "[A-Za-z0-9_-]+") String cookieName) {
    @Override
    public String toString() {
      return "Refresh[redacted]";
    }
  }

  @Override
  public String toString() {
    return "SecurityProperties[redacted]";
  }
}
