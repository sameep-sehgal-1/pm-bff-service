package com.pmbotservice.security;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.ApplicationContext;
import org.springframework.test.web.servlet.client.RestTestClient;

@SpringBootTest(
    webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
    properties = {"auth.enabled=false", "ml-agent.mode=mock"})
class LocalChatSecurityTest {
  @LocalServerPort int port;
  @Autowired ApplicationContext context;

  @Test
  void localChatNeedsTenantButNoCredentials() {
    assertThat(context.getBeansOfType(Tokens.class)).isEmpty();
    assertThat(context.getBeansOfType(DataLayerAuthClient.class)).isEmpty();
    var client = RestTestClient.bindToServer().baseUrl("http://localhost:" + port).build();
    String chat = "/back-office-ai-pm/api/v1/chat/messages";
    String signin = "/back-office-ai-pm/api/v1/signin";
    client
        .get()
        .uri("/v3/api-docs")
        .exchange()
        .expectStatus()
        .isOk()
        .expectBody()
        .jsonPath("$.paths['/back-office-ai-pm/api/v1/refresh']")
        .doesNotExist()
        .jsonPath("$.paths['/back-office-ai-pm/api/v1/logout']")
        .doesNotExist()
        .jsonPath("$.components.securitySchemes.JWE")
        .doesNotExist()
        .jsonPath("$.paths['" + signin + "']")
        .doesNotExist()
        .jsonPath("$.paths['" + chat + "'].post.security")
        .doesNotExist();
    client.post().uri(signin).exchange().expectStatus().isNotFound();
    client.get().uri("/actuator/health").exchange().expectStatus().is4xxClientError();
    client
        .post()
        .uri(chat)
        .body(Map.of("message", "hello"))
        .exchange()
        .expectStatus()
        .isBadRequest();
    client
        .post()
        .uri(chat)
        .header("tenant", "local-test")
        .header("X-Org-Id", "org-1")
        .body(Map.of("message", "hello"))
        .exchange()
        .expectStatus()
        .isOk();
  }
}
