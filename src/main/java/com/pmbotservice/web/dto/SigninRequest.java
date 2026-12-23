package com.pmbotservice.web.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.*;

public record SigninRequest(
    @NotBlank @Size(min = 3, max = 150) @Pattern(regexp = "[A-Za-z0-9._@+-]+") String username,
    @Schema(format = "password", accessMode = Schema.AccessMode.WRITE_ONLY)
        @NotBlank
        @Size(max = 72)
        String password) {
  @Override
  public String toString() {
    return "SigninRequest[redacted]";
  }
}
