package com.pmbotservice.web.controller;

import static org.assertj.core.api.Assertions.assertThat;

import com.cmbotservice.mlagent.grpc.v1.AnswerEvent;
import com.google.protobuf.util.JsonFormat;
import com.pmbotservice.context.RequestHeaders;
import com.pmbotservice.sse.SseEvents;
import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.client.RestTestClient;

/**
 * Full-stack (real Spring context, random port, real HTTP) tests of the one endpoint this service
 * exposes, using the default {@code MockMlAgentClient}. Verifies that the ML Agent's own events
 * reach the wire untranslated (event names, field names, nesting), their ordering, validation,
 * transport-failure-as-service_error-event, and correlation ID propagation — the behaviors a
 * frontend integrator actually depends on.
 *
 * <p>Uses Spring Boot 4's {@code RestTestClient} (the unified successor to {@code WebTestClient}
 * for this purpose), bound directly to the random port the test server started on — simpler and
 * more portable across app types than relying on Boot's own test-client auto-configuration to guess
 * the right binding.
 */
@SpringBootTest(
    webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
    properties = "auth.enabled=true")
class ChatControllerTest extends com.pmbotservice.TestDatabase {
  private String authorization;
  private static final String SIGNIN = "/back-office-ai-pm/api/v1/signin";
  private static final String CHAT = "/back-office-ai-pm/api/v1/chat/messages";
  @Autowired private org.springframework.jdbc.core.JdbcTemplate jdbc;
  private String username;
  private String password;

  @LocalServerPort private int port;

  @Autowired private CircuitBreaker mlAgentCircuitBreaker;

  private RestTestClient restTestClient;

  @BeforeEach
  void setUp() {
    restTestClient = RestTestClient.bindToServer().baseUrl("http://localhost:" + port).build();
    // The breaker is a context-wide singleton: a failure-scenario test (each failed
    // attempt, retries included, counts toward it) must not open it for the next test.
    mlAgentCircuitBreaker.reset();
    username = "user" + java.util.UUID.randomUUID();
    password = java.util.UUID.randomUUID().toString();
    String hash =
        new org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder(10).encode(password);
    jdbc.update(
        "insert into core.users (user_id,tenant_id,username,password_hash) values (?,?,?,?)",
        java.util.UUID.randomUUID(),
        java.util.UUID.fromString(TENANT),
        username,
        hash);
    var response =
        restTestClient
            .post()
            .uri(SIGNIN)
            .body(Map.of("username", username, "password", password, "tenant", "untrusted"))
            .exchange()
            .expectStatus()
            .isOk()
            .expectBody()
            .jsonPath("$.username")
            .isEqualTo(username)
            .jsonPath("$.passwordHash")
            .doesNotExist()
            .jsonPath("$.tenantName")
            .isEqualTo("Test bank")
            .jsonPath("$.tenantId")
            .isEqualTo(TENANT)
            .returnResult();
    authorization =
        "Bearer "
            + new tools.jackson.databind.ObjectMapper()
                .readTree(response.getResponseBody())
                .get("token")
                .asString();
  }

  @Test
  void successfulChatRequest_streamsEventsInOrderAndEchoesCorrelationId() {
    restTestClient
        .post()
        .uri("/back-office-ai-pm/api/v1/chat/messages")
        .header("Authorization", authorization)
        .header("tenant", TENANT)
        .header("X-Org-Id", "org-1")
        .header(RequestHeaders.CORRELATION_ID, "test-corr-abc")
        .contentType(MediaType.APPLICATION_JSON)
        .accept(MediaType.TEXT_EVENT_STREAM)
        .body(Map.of("message", "Give me an overview of the active policies"))
        .exchange()
        .expectStatus()
        .isOk()
        .expectHeader()
        .valueEquals(RequestHeaders.CORRELATION_ID, "test-corr-abc")
        .expectBody(String.class)
        .value(
            body -> {
              assertThat(body)
                  .contains(
                      "event:tool_call",
                      "event:tool_result",
                      "event:chunk",
                      "event:component",
                      "event:payload",
                      "event:done");
              int toolCall = body.indexOf("event:tool_call");
              int toolResult = body.indexOf("event:tool_result");
              int firstChunk = body.indexOf("event:chunk");
              int component = body.indexOf("event:component");
              int nextChunk = body.indexOf("event:chunk", component);
              int payload = body.indexOf("event:payload");
              int done = body.indexOf("event:done");
              assertThat(toolCall).isLessThan(toolResult);
              assertThat(toolResult).isLessThan(firstChunk);
              assertThat(firstChunk).isLessThan(component);
              assertThat(component).isLessThan(nextChunk);
              assertThat(nextChunk).isLessThan(payload);
              assertThat(payload).isLessThan(done);
            });
  }

  @Test
  void responseBody_isTheAgentsOwnContract_withNoBackendRenamingOrWrapping() {
    restTestClient
        .post()
        .uri("/back-office-ai-pm/api/v1/chat/messages")
        .header("Authorization", authorization)
        .header("tenant", TENANT)
        .header("X-Org-Id", "org-1")
        .contentType(MediaType.APPLICATION_JSON)
        .accept(MediaType.TEXT_EVENT_STREAM)
        .body(Map.of("message", "Give me an overview of the active policies"))
        .exchange()
        .expectStatus()
        .isOk()
        .expectBody(String.class)
        .value(
            body -> {
              // The agent's proto field names and nesting, verbatim.
              assertThat(body)
                  .contains(
                      "data:{\"tool_call\":{\"tool_call_id\":",
                      "\"args_json\":",
                      "data:{\"tool_result\":{\"tool_call_id\":",
                      "\"status\":\"STATUS_OK\"",
                      "\"row_count\":",
                      "data:{\"chunk\":{\"delta\":",
                      "data:{\"component\":{\"policy_recommendation\":"
                          + "{\"change_type\":\"CHANGE_TYPE_NEW\"",
                      "data:{\"payload\":{\"policy_manager_answer_payload\":{"
                          + "\"recommendation\":{\"change_type\":\"CHANGE_TYPE_NEW\"",
                      "\"policy\":{\"channels\":",
                      "\"condition_groups\":[{\"join\":",
                      "data:{\"done\":{\"stop_reason\":\"STOP_REASON_COMPLETED\"",
                      "\"latency_ms\":",
                      "\"tokens_in\":",
                      "\"tokens_out\":");
              // None of the former backend-owned event names or field names.
              assertThat(body)
                  .doesNotContain(
                      "event:stream-start",
                      "event:stream-complete",
                      "event:message",
                      "event:tool-call",
                      "event:tool-result",
                      "messageId",
                      "toolCallId",
                      "argsJson",
                      "rowCount",
                      "keySignals",
                      "totalChunks",
                      "truncated",
                      "\"content\":",
                      "\"sequence\":");
            });
  }

  @Test
  void requestWithHistory_isAcceptedAndStreamsNormally() {
    restTestClient
        .post()
        .uri("/back-office-ai-pm/api/v1/chat/messages")
        .header("Authorization", authorization)
        .header("tenant", TENANT)
        .header("X-Org-Id", "org-1")
        .contentType(MediaType.APPLICATION_JSON)
        .accept(MediaType.TEXT_EVENT_STREAM)
        .body(
            Map.of(
                "history",
                java.util.List.of(
                    Map.of("role", "user", "content", "List the active policies"),
                    Map.of("role", "assistant", "content", "Here's a summary...")),
                "message",
                "Which rules make up the velocity policy?"))
        .exchange()
        .expectStatus()
        .isOk()
        .expectBody(String.class)
        .value(body -> assertThat(body).contains("event:chunk", "event:done"));
  }

  @Test
  void historyTurnWithMissingNullEmptyOrBlankContent_isAccepted() {
    java.util.Map<String, Object> nullContent = new java.util.HashMap<>();
    nullContent.put("role", "assistant");
    nullContent.put("content", null);

    restTestClient
        .post()
        .uri("/back-office-ai-pm/api/v1/chat/messages")
        .header("Authorization", authorization)
        .header("tenant", TENANT)
        .header("X-Org-Id", "org-1")
        .contentType(MediaType.APPLICATION_JSON)
        .accept(MediaType.TEXT_EVENT_STREAM)
        .body(
            Map.of(
                "history",
                java.util.List.of(
                    Map.of("role", "user"),
                    nullContent,
                    Map.of("role", "user", "content", ""),
                    Map.of("role", "assistant", "content", "   ")),
                "message",
                "Which rules make up the velocity policy?"))
        .exchange()
        .expectStatus()
        .isOk()
        .expectBody(String.class)
        .value(body -> assertThat(body).contains("event:chunk", "event:done"));
  }

  @Test
  void blankMessage_returns400ValidationError() {
    restTestClient
        .post()
        .uri("/back-office-ai-pm/api/v1/chat/messages")
        .header("Authorization", authorization)
        .header("tenant", TENANT)
        .header("X-Org-Id", "org-1")
        .contentType(MediaType.APPLICATION_JSON)
        .body(Map.of("message", ""))
        .exchange()
        .expectStatus()
        .isBadRequest()
        .expectBody()
        .jsonPath("$.errorCode")
        .isEqualTo("VALIDATION_ERROR");
  }

  @Test
  void policyContextAndEffortInTheBody_areAccepted_andNoChangeTriggerStreamsANoChangePayload() {
    restTestClient
        .post()
        .uri("/back-office-ai-pm/api/v1/chat/messages")
        .header("Authorization", authorization)
        .header("tenant", TENANT)
        .header("X-Org-Id", "org-1")
        .contentType(MediaType.APPLICATION_JSON)
        .accept(MediaType.TEXT_EVENT_STREAM)
        .body(
            Map.of(
                "message",
                "Is a new policy needed? trigger:no-change",
                "policyContext",
                Map.of("policySetId", "baseline-01"),
                "effort",
                "EFFORT_HIGH"))
        .exchange()
        .expectStatus()
        .isOk()
        .expectBody(String.class)
        .value(
            body ->
                assertThat(body)
                    .contains(
                        // the mock's tool call echoes the policy set id it was sent
                        "baseline-01",
                        "event:payload",
                        "\"change_type\":\"CHANGE_TYPE_NO_CHANGE\"",
                        "event:done")
                    .doesNotContain("\"policy\":{"));
  }

  @Test
  void unknownEffortValue_returns400ValidationError() {
    restTestClient
        .post()
        .uri("/back-office-ai-pm/api/v1/chat/messages")
        .header("Authorization", authorization)
        .header("tenant", TENANT)
        .header("X-Org-Id", "org-1")
        .contentType(MediaType.APPLICATION_JSON)
        .body(Map.of("message", "hello", "effort", "EFFORT_ULTRA"))
        .exchange()
        .expectStatus()
        .isBadRequest();
  }

  @Test
  void answerTrigger_streamsTextAndDone_withoutAPayloadEvent() {
    restTestClient
        .post()
        .uri("/back-office-ai-pm/api/v1/chat/messages")
        .header("Authorization", authorization)
        .header("tenant", TENANT)
        .header("X-Org-Id", "org-1")
        .contentType(MediaType.APPLICATION_JSON)
        .accept(MediaType.TEXT_EVENT_STREAM)
        .body(Map.of("message", "How many policies are active? trigger:answer"))
        .exchange()
        .expectStatus()
        .isOk()
        .expectBody(String.class)
        .value(
            body ->
                assertThat(body)
                    .contains("event:chunk", "event:done")
                    .doesNotContain("event:payload"));
  }

  @Test
  void operatorIdInTheBody_isAccepted() {
    restTestClient
        .post()
        .uri("/back-office-ai-pm/api/v1/chat/messages")
        .header("Authorization", authorization)
        .header("tenant", TENANT)
        .header("X-Org-Id", "org-1")
        .contentType(MediaType.APPLICATION_JSON)
        .body(Map.of("operatorId", "op-7", "message", "hello"))
        .exchange()
        .expectStatus()
        .isOk();
  }

  @ParameterizedTest
  @ValueSource(
      strings = {
        ChatController.SSE_EXAMPLE_NEW_POLICY,
        ChatController.SSE_EXAMPLE_NO_CHANGE,
        ChatController.SSE_EXAMPLE_NO_PAYLOAD,
        ChatController.SSE_EXAMPLE_AGENT_ERROR
      })
  void everySwaggerExampleDataLine_isAValidAnswerEvent_underTheCurrentContract(String example)
      throws Exception {
    // The strict parser rejects unknown fields/enum values, so a stale example fails here.
    List<String> dataLines =
        example.lines().filter(l -> l.startsWith("data:")).map(l -> l.substring(5)).toList();
    assertThat(dataLines).isNotEmpty();
    for (String json : dataLines) {
      AnswerEvent.Builder parsed = AnswerEvent.newBuilder();
      JsonFormat.parser().merge(json, parsed);
      assertThat(parsed.getEventCase()).isNotEqualTo(AnswerEvent.EventCase.EVENT_NOT_SET);
      // And it is exactly what this backend would put on the stream for that event.
      assertThat(SseEvents.toJson(parsed.build())).isEqualTo(json);
    }
  }

  @Test
  void unknownBodyField_isIgnored() {
    restTestClient
        .post()
        .uri("/back-office-ai-pm/api/v1/chat/messages")
        .header("Authorization", authorization)
        .header("tenant", TENANT)
        .header("X-Org-Id", "org-1")
        .contentType(MediaType.APPLICATION_JSON)
        .body(Map.of("unknownField", "bad value!", "message", "hello"))
        .exchange()
        .expectStatus()
        .isOk();
  }

  @Test
  void rejectsInvalidCredentialsAndScopes() {
    restTestClient.post().uri(CHAT).exchange().expectStatus().isUnauthorized();
    restTestClient
        .post()
        .uri(CHAT)
        .header("Authorization", "Bearer abc")
        .exchange()
        .expectStatus()
        .isUnauthorized();
    restTestClient
        .post()
        .uri(CHAT)
        .header("Authorization", authorization)
        .header("tenant", TENANT)
        .body(Map.of("message", "hello"))
        .exchange()
        .expectStatus()
        .isOk();
    restTestClient
        .post()
        .uri(CHAT)
        .header("Authorization", authorization)
        .header("X-Org-Id", "org-1")
        .exchange()
        .expectStatus()
        .isForbidden();
    restTestClient
        .post()
        .uri(CHAT)
        .header("Authorization", authorization)
        .header("tenant", TENANT)
        .header("X-Org-Id", "other")
        .body(Map.of("message", "hello"))
        .exchange()
        .expectStatus()
        .isOk();
    restTestClient
        .post()
        .uri(CHAT)
        .header("Authorization", authorization)
        .header("tenant", java.util.UUID.randomUUID().toString())
        .header("X-Org-Id", "org-1")
        .exchange()
        .expectStatus()
        .isForbidden();
  }

  @Test
  void signsInAcrossTenantsAndRejectsCaseInsensitiveDuplicates() {
    var tenantId = java.util.UUID.randomUUID();
    var code = tenantId.toString();
    jdbc.update(
        "insert into core.tenants (tenant_id,tenant_code,tenant_name,status,created_at) values (?,?,?,'ACTIVE',now())",
        tenantId,
        code,
        "Other bank");
    String otherUsername = "Other.Admin_+@-" + "x".repeat(99) + java.util.UUID.randomUUID();
    assertThat(otherUsername).hasSize(150);
    var otherPassword = java.util.UUID.randomUUID().toString();
    var hash =
        new org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder(10)
            .encode(otherPassword);
    jdbc.update(
        "insert into core.users (user_id,tenant_id,username,password_hash) values (?,?,?,?)",
        java.util.UUID.randomUUID(),
        tenantId,
        otherUsername,
        hash);
    var result =
        restTestClient
            .post()
            .uri(SIGNIN)
            .header("tenant", TENANT)
            .body(
                Map.of(
                    "username",
                    otherUsername.toLowerCase(java.util.Locale.ROOT),
                    "password",
                    otherPassword,
                    "tenant",
                    TENANT))
            .exchange()
            .expectStatus()
            .isOk()
            .expectBody()
            .jsonPath("$.username")
            .isEqualTo(otherUsername)
            .jsonPath("$.tenantName")
            .isEqualTo("Other bank")
            .jsonPath("$.tenantId")
            .isEqualTo(code)
            .returnResult();
    String otherAuth =
        "Bearer "
            + new tools.jackson.databind.ObjectMapper()
                .readTree(result.getResponseBody())
                .get("token")
                .asString();
    restTestClient
        .post()
        .uri(CHAT)
        .header("Authorization", otherAuth)
        .header("tenant", code)
        .body(Map.of("message", "hello"))
        .exchange()
        .expectStatus()
        .isOk();
    restTestClient
        .post()
        .uri(CHAT)
        .header("Authorization", otherAuth)
        .header("tenant", TENANT)
        .body(Map.of("message", "hello"))
        .exchange()
        .expectStatus()
        .isForbidden();
    restTestClient
        .post()
        .uri(SIGNIN)
        .body(Map.of("username", username, "password", password))
        .exchange()
        .expectStatus()
        .isOk()
        .expectBody()
        .jsonPath("$.tenantId")
        .isEqualTo(TENANT);

    jdbc.update("update core.tenants set status='INACTIVE' where tenant_id=?", tenantId);
    restTestClient
        .post()
        .uri(SIGNIN)
        .body(
            Map.of(
                "username",
                otherUsername.toLowerCase(java.util.Locale.ROOT),
                "password",
                otherPassword))
        .exchange()
        .expectStatus()
        .isUnauthorized();
    restTestClient
        .post()
        .uri(CHAT)
        .header("Authorization", otherAuth)
        .header("tenant", code)
        .exchange()
        .expectStatus()
        .isUnauthorized();

    jdbc.update("update core.tenants set status='ACTIVE' where tenant_id=?", tenantId);
    jdbc.update(
        "update core.users set username=? where tenant_id=?",
        username.toUpperCase(java.util.Locale.ROOT),
        tenantId);
    restTestClient
        .post()
        .uri(SIGNIN)
        .body(Map.of("username", username, "password", otherPassword))
        .exchange()
        .expectStatus()
        .isOk()
        .expectBody()
        .jsonPath("$.tenantId")
        .isEqualTo(code);
    restTestClient
        .post()
        .uri(SIGNIN)
        .body(Map.of("username", username, "password", password))
        .exchange()
        .expectStatus()
        .isOk()
        .expectBody()
        .jsonPath("$.tenantId")
        .isEqualTo(TENANT);
    jdbc.update(
        "update core.users set password_hash=? where tenant_id=?",
        new org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder(10).encode(password),
        tenantId);
    restTestClient
        .post()
        .uri(SIGNIN)
        .header("tenant", TENANT)
        .body(Map.of("username", username, "password", password))
        .exchange()
        .expectStatus()
        .isUnauthorized();

    org.assertj.core.api.Assertions.assertThatThrownBy(
            () ->
                jdbc.update(
                    "insert into core.users (user_id,tenant_id,username,password_hash) values (?,?,?,?)",
                    java.util.UUID.randomUUID(),
                    tenantId,
                    username,
                    hash))
        .isInstanceOf(org.springframework.dao.DuplicateKeyException.class);
  }

  @Test
  void rejectsInvalidUsernameFormats() {
    for (String invalid : List.of("ab", "a".repeat(151), "bad name", "bad/name")) {
      restTestClient
          .post()
          .uri(SIGNIN)
          .body(Map.of("username", invalid, "password", password))
          .exchange()
          .expectStatus()
          .isBadRequest();
    }
  }

  @Test
  void invalidCredentialsAndRevocation() {
    for (var body :
        List.of(
            Map.of("username", username, "password", "wrong"),
            Map.of("username", "unknown-" + username, "password", password))) {
      restTestClient
          .post()
          .uri(SIGNIN)
          .body(body)
          .exchange()
          .expectStatus()
          .isUnauthorized()
          .expectBody()
          .jsonPath("$.message")
          .isEqualTo("Invalid username or password");
    }
    restTestClient
        .post()
        .uri(SIGNIN)
        .body(Map.of("username", username, "password", ""))
        .exchange()
        .expectStatus()
        .isBadRequest();
    for (String status : List.of("LOCKED", "INACTIVE")) {
      jdbc.update("update core.users set status=? where username=?", status, username);
      restTestClient
          .post()
          .uri(SIGNIN)
          .body(Map.of("username", username, "password", password))
          .exchange()
          .expectStatus()
          .isUnauthorized();
      restTestClient
          .post()
          .uri(CHAT)
          .header("Authorization", authorization)
          .header("tenant", TENANT)
          .header("X-Org-Id", "org-1")
          .exchange()
          .expectStatus()
          .isUnauthorized();
    }
  }

  @Test
  void rejectsDuplicateScopeAndLegacyCookies() {
    restTestClient
        .post()
        .uri(CHAT)
        .header("Cookie", "SESSION=untrusted")
        .header("tenant", TENANT)
        .header("X-Org-Id", "org-1")
        .exchange()
        .expectStatus()
        .isUnauthorized()
        .expectBody()
        .jsonPath("$.errorCode")
        .isEqualTo("UNAUTHORIZED");
    restTestClient
        .post()
        .uri(CHAT)
        .header("Authorization", authorization)
        .header("tenant", TENANT, "other")
        .exchange()
        .expectStatus()
        .isForbidden()
        .expectBody()
        .jsonPath("$.errorCode")
        .isEqualTo("FORBIDDEN");
  }

  @Test
  void rejectsOversizeUtf8PasswordAndDoesNotEchoIt() {
    String oversized = "\u00e9".repeat(40);
    var result =
        restTestClient
            .post()
            .uri(SIGNIN)
            .body(Map.of("username", username, "password", oversized))
            .exchange()
            .expectStatus()
            .isUnauthorized()
            .expectBody()
            .returnResult();
    assertThat(new String(result.getResponseBody(), java.nio.charset.StandardCharsets.UTF_8))
        .doesNotContain(oversized);
  }

  @Test
  void publicDocumentationAndPreflight() {
    restTestClient
        .get()
        .uri("/v3/api-docs")
        .exchange()
        .expectStatus()
        .isOk()
        .expectBody()
        .jsonPath("$.components.securitySchemes.JWE.bearerFormat")
        .isEqualTo("JWE")
        .jsonPath("$.paths['/back-office-ai-pm/api/v1/signup']")
        .doesNotExist()
        .jsonPath("$.paths['" + SIGNIN + "'].post")
        .exists()
        .jsonPath("$.paths['" + SIGNIN + "'].post.security")
        .doesNotExist()
        .jsonPath("$.paths['" + CHAT + "'].post.security")
        .exists();
    restTestClient.get().uri("/swagger-ui.html").exchange().expectStatus().is3xxRedirection();
    restTestClient.get().uri("/webjars/swagger-ui/index.html").exchange().expectStatus().isOk();
    restTestClient
        .options()
        .uri(CHAT)
        .header("Origin", "https://test.example")
        .header("Access-Control-Request-Method", "POST")
        .exchange()
        .expectStatus()
        .isOk();
  }

  @Test
  void transportFailure_streamsAServiceErrorEventInsteadOfAnHttpErrorStatus() {
    restTestClient
        .post()
        .uri("/back-office-ai-pm/api/v1/chat/messages")
        .header("Authorization", authorization)
        .header("tenant", TENANT)
        .header("X-Org-Id", "org-1")
        .contentType(MediaType.APPLICATION_JSON)
        .accept(MediaType.TEXT_EVENT_STREAM)
        .body(Map.of("message", "trigger:error"))
        .exchange()
        .expectStatus()
        .isOk()
        .expectBody(String.class)
        .value(
            body -> {
              assertThat(body).contains("event:service_error", "\"errorCode\":\"ML_AGENT_ERROR\"");
              assertThat(body).doesNotContain("event:error\n");
            });
  }

  @Test
  void agentErrorEvent_isForwardedUntouched_notReplacedByAServiceError() {
    restTestClient
        .post()
        .uri("/back-office-ai-pm/api/v1/chat/messages")
        .header("Authorization", authorization)
        .header("tenant", TENANT)
        .header("X-Org-Id", "org-1")
        .contentType(MediaType.APPLICATION_JSON)
        .accept(MediaType.TEXT_EVENT_STREAM)
        .body(Map.of("message", "trigger:agent-error"))
        .exchange()
        .expectStatus()
        .isOk()
        .expectBody(String.class)
        .value(
            body -> {
              assertThat(body)
                  .contains(
                      "event:error",
                      "data:{\"error\":{\"code\":\"ERROR_CODE_DATA_UNAVAILABLE\",\"retryable\":true}}");
              assertThat(body).doesNotContain("service_error", "errorCode");
            });
  }

  @Test
  void emptyResponseScenario_streamsOnlyDone() {
    restTestClient
        .post()
        .uri("/back-office-ai-pm/api/v1/chat/messages")
        .header("Authorization", authorization)
        .header("tenant", TENANT)
        .header("X-Org-Id", "org-1")
        .contentType(MediaType.APPLICATION_JSON)
        .accept(MediaType.TEXT_EVENT_STREAM)
        .body(Map.of("message", "trigger:empty"))
        .exchange()
        .expectStatus()
        .isOk()
        .expectBody(String.class)
        .value(
            body -> {
              assertThat(body).contains("event:done");
              assertThat(body).doesNotContain("event:chunk", "event:payload");
            });
  }

  @Test
  void unknownRoute_returns404() {
    restTestClient
        .post()
        .uri("/back-office-ai-pm/api/v1/chat/does-not-exist")
        .header("Authorization", authorization)
        .header("tenant", TENANT)
        .header("X-Org-Id", "org-1")
        .contentType(MediaType.APPLICATION_JSON)
        .body(Map.of())
        .exchange()
        .expectStatus()
        .isNotFound();
  }
}
