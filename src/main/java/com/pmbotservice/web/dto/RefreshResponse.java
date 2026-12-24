package com.pmbotservice.web.dto;

public record RefreshResponse(String token, long expiresIn) {
  @Override
  public String toString() {
    return "RefreshResponse[redacted]";
  }
}
