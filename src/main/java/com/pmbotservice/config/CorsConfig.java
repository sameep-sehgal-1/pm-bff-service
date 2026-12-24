package com.pmbotservice.config;

import com.pmbotservice.context.RequestHeaders;
import com.pmbotservice.web.ApiPaths;
import java.util.List;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.*;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.web.cors.CorsConfiguration;
import org.springframework.web.cors.reactive.*;

@Configuration
public class CorsConfig {
  @Bean
  @Order(Ordered.HIGHEST_PRECEDENCE + 2)
  CorsWebFilter corsWebFilter(
      @Value("${chatbot.cors.allowed-origins}") List<String> origins, ApiProperties api) {
    CorsConfiguration config = new CorsConfiguration();
    config.setAllowedOriginPatterns(origins);
    config.setAllowedMethods(List.of("GET", "POST", "OPTIONS"));
    config.setAllowedHeaders(List.of("*"));
    config.setExposedHeaders(List.of(RequestHeaders.CORRELATION_ID));

    // Never reflect wildcard origins for cookie-bearing endpoints, including development.
    CorsConfiguration credentials = new CorsConfiguration();
    credentials.setAllowedOrigins(
        origins.stream()
            .filter(o -> !o.contains("*") && (o.startsWith("https://") || o.startsWith("http://")))
            .toList());
    credentials.setAllowCredentials(true);
    credentials.setAllowedMethods(List.of("POST", "OPTIONS"));
    credentials.setAllowedHeaders(List.of("*"));
    credentials.setExposedHeaders(config.getExposedHeaders());

    UrlBasedCorsConfigurationSource source = new UrlBasedCorsConfigurationSource();
    for (String path : List.of(ApiPaths.SIGNIN, ApiPaths.REFRESH, ApiPaths.LOGOUT)) {
      source.registerCorsConfiguration(api.fullPath(path), credentials);
    }
    source.registerCorsConfiguration("/**", config);
    return new CorsWebFilter(source);
  }
}
