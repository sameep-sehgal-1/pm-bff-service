package com.pmbotservice.security;

import jakarta.validation.constraints.*;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

@ConfigurationProperties("database")
@Validated
record DatabaseSettings(
    @NotBlank String name,
    @Pattern(regexp = "core") @NotBlank String schema,
    @Positive int validationTimeoutSeconds) {}
