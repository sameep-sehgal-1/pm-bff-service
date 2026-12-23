package com.pmbotservice.security;

import com.pmbotservice.config.ApiProperties;
import com.pmbotservice.web.ApiPaths;
import java.net.InetAddress;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.web.server.WebServerFactoryCustomizer;
import org.springframework.boot.web.server.reactive.ConfigurableReactiveWebServerFactory;
import org.springframework.context.annotation.*;
import org.springframework.core.annotation.Order;
import org.springframework.http.HttpMethod;
import org.springframework.security.config.web.server.ServerHttpSecurity;
import org.springframework.security.web.server.SecurityWebFilterChain;

@Configuration
@ConditionalOnProperty(prefix = "auth", name = "enabled", havingValue = "false")
@Slf4j
class LocalChatSecurity {
  @Bean
  WebServerFactoryCustomizer<ConfigurableReactiveWebServerFactory> loopbackOnly() {
    return factory -> factory.setAddress(InetAddress.getLoopbackAddress());
  }

  @Bean
  @Order(2)
  SecurityWebFilterChain localChat(ServerHttpSecurity http, ApiProperties api) {
    log.warn(
        "Authentication disabled for local chat. Listening on loopback only. Tenant headers are unverified. Actuator access is denied.");
    return SecurityConfig.stateless(http)
        .authorizeExchange(
            a ->
                a.pathMatchers(HttpMethod.POST, api.fullPath(ApiPaths.CHAT_MESSAGES))
                    .permitAll()
                    .anyExchange()
                    .denyAll())
        .build();
  }
}
