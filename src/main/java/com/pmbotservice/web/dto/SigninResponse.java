package com.pmbotservice.web.dto;

import java.util.UUID;

public record SigninResponse(
    String username, String tenantName, UUID tenantId, String token, long expiresIn) {
  @Override
  public String toString() {
    return "SigninResponse[redacted]";
  }
}
