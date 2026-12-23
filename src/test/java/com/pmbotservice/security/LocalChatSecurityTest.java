package com.pmbotservice.security;

import static org.assertj.core.api.Assertions.assertThat;

import com.pmbotservice.TestDatabase;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.ApplicationContext;
import org.springframework.test.web.servlet.client.RestTestClient;

@SpringBootTest(
    webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
    properties = "auth.enabled=false")
class LocalChatSecurityTest extends TestDatabase {
  @LocalServerPort int port;
  @Autowired ApplicationContext context;

  @Test
  void localChatNeedsTenantButNoCredentials() {
    assertThat(context.getBeansOfType(Tokens.class)).isEmpty();
    assertThat(context.getBeansOfType(DatabaseValidation.class)).hasSize(1);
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
        .header("tenant", TENANT)
        .header("X-Org-Id", "org-1")
        .body(Map.of("message", "hello"))
        .exchange()
        .expectStatus()
        .isOk();
  }
}
