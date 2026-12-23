package com.pmbotservice.config;

import com.pmbotservice.context.RequestHeaders;
import com.pmbotservice.security.SecurityProperties;
import com.pmbotservice.web.controller.SigninController;
import io.swagger.v3.oas.models.*;
import io.swagger.v3.oas.models.info.Info;
import io.swagger.v3.oas.models.media.StringSchema;
import io.swagger.v3.oas.models.parameters.Parameter;
import io.swagger.v3.oas.models.security.*;
import org.springdoc.core.customizers.OperationCustomizer;
import org.springframework.context.annotation.*;

@Configuration
public class OpenApiConfig {
  @Bean
  OpenAPI api(SecurityProperties settings) {
    OpenAPI api =
        new OpenAPI().info(new Info().title("Policy Manager Chatbot Backend").version("v1"));
    if (!settings.enabled()) return api;
    SecurityScheme scheme = new SecurityScheme();
    if ("Authorization".equalsIgnoreCase(settings.header())
        && "Bearer".equalsIgnoreCase(settings.prefix())) {
      scheme.type(SecurityScheme.Type.HTTP).scheme("bearer").bearerFormat("JWE");
    } else {
      scheme
          .type(SecurityScheme.Type.APIKEY)
          .name(settings.header())
          .in(SecurityScheme.In.HEADER)
          .description("Enter " + settings.prefix() + " followed by a space and the JWE");
    }
    return api.components(new Components().addSecuritySchemes("JWE", scheme));
  }

  @Bean
  OperationCustomizer headers(SecurityProperties settings) {
    return (operation, handler) -> {
      if (handler.getBeanType() == SigninController.class) return operation;
      if (settings.enabled()) operation.addSecurityItem(new SecurityRequirement().addList("JWE"));
      return operation
          .addParametersItem(header(RequestHeaders.TENANT_ID, "Tenant UUID", true))
          .addParametersItem(
              header(
                  RequestHeaders.ORGANIZATION_ID,
                  "Optional organization ID forwarded to the ML Agent",
                  false))
          .addParametersItem(
              header(RequestHeaders.CORRELATION_ID, "Request correlation ID", false));
    };
  }

  private Parameter header(String name, String description, boolean required) {
    return new Parameter()
        .in("header")
        .name(name)
        .schema(new StringSchema())
        .description(description)
        .required(required);
  }
}
