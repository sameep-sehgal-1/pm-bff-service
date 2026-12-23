package com.pmbotservice.security;

import static org.springframework.security.web.server.util.matcher.ServerWebExchangeMatchers.*;

import com.pmbotservice.config.ApiProperties;
import com.pmbotservice.web.ApiPaths;
import java.time.Clock;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.*;
import org.springframework.core.annotation.Order;
import org.springframework.http.HttpMethod;
import org.springframework.security.config.annotation.web.reactive.EnableWebFluxSecurity;
import org.springframework.security.config.web.server.*;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.web.server.SecurityWebFilterChain;
import org.springframework.security.web.server.context.NoOpServerSecurityContextRepository;
import org.springframework.security.web.server.savedrequest.NoOpServerRequestCache;
import tools.jackson.databind.ObjectMapper;

@Configuration
@EnableWebFluxSecurity
class SecurityConfig {
  @Bean
  @AuthenticationEnabled
  Clock clock() {
    return Clock.systemUTC();
  }

  @Bean
  @AuthenticationEnabled
  PasswordEncoder encoder(SecurityProperties settings) {
    return new BCryptPasswordEncoder(settings.bcryptCost());
  }

  // WebFlux equivalent of servlet SessionCreationPolicy.STATELESS.
  static ServerHttpSecurity stateless(ServerHttpSecurity http) {
    return http.csrf(c -> c.disable())
        .httpBasic(c -> c.disable())
        .formLogin(c -> c.disable())
        .logout(c -> c.disable())
        .securityContextRepository(NoOpServerSecurityContextRepository.getInstance())
        .requestCache(c -> c.requestCache(NoOpServerRequestCache.getInstance()));
  }

  @Bean
  @Order(1)
  SecurityWebFilterChain publicEndpoints(
      ServerHttpSecurity http,
      ApiProperties api,
      @Value("${springdoc.swagger-ui.path}") String ui,
      @Value("${springdoc.api-docs.path}") String docs) {
    return stateless(http)
        .securityMatcher(
            matchers(
                pathMatchers(HttpMethod.POST, api.fullPath(ApiPaths.SIGNIN)),
                pathMatchers(
                    HttpMethod.GET,
                    ui,
                    "/swagger-ui/**",
                    "/webjars/swagger-ui/**",
                    docs,
                    docs + "/**",
                    docs + ".yaml")))
        .authorizeExchange(a -> a.anyExchange().permitAll())
        .build();
  }

  @Bean
  @AuthenticationEnabled
  @Order(2)
  SecurityWebFilterChain protectedEndpoints(
      ServerHttpSecurity http,
      SecurityProperties settings,
      Authenticator authenticator,
      ScopePolicy policy,
      ObjectMapper mapper) {
    return stateless(http)
        .addFilterAt(
            new JweFilter(settings, authenticator, policy, mapper),
            SecurityWebFiltersOrder.AUTHENTICATION)
        .authorizeExchange(a -> a.anyExchange().authenticated())
        .build();
  }
}
