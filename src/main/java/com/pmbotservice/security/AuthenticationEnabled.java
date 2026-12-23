package com.pmbotservice.security;

import java.lang.annotation.*;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;

@Target({ElementType.TYPE, ElementType.METHOD})
@Retention(RetentionPolicy.RUNTIME)
@ConditionalOnProperty(
    prefix = "auth",
    name = "enabled",
    havingValue = "true",
    matchIfMissing = true)
public @interface AuthenticationEnabled {}
