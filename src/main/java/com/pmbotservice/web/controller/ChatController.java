package com.pmbotservice.web.controller;

import com.pmbotservice.context.RequestContext;
import com.pmbotservice.context.RequestContextResolver;
import com.pmbotservice.service.ChatOrchestrationService;
import com.pmbotservice.web.ApiPaths;
import com.pmbotservice.web.dto.ChatRequest;
import com.pmbotservice.web.dto.ErrorResponse;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.ExampleObject;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import org.springframework.http.MediaType;
import org.springframework.http.codec.ServerSentEvent;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ServerWebExchange;
import reactor.core.publisher.Flux;

/**
 * The one endpoint this stateless orchestrator exposes: forward a chat message to the ML Agent and
 * stream its response back over SSE, event for event, untranslated. There is no conversation
 * resource here to create, fetch, or close — see {@link ChatRequest} and the SSE contract
 * documented on {@link #sendMessage}. Fully non-blocking: the returned {@code Flux} is subscribed
 * and written by Reactor Netty as elements arrive, never buffered.
 */
@RestController
@Tag(
    name = "Chat",
    description =
        "Stateless chat message orchestration — forwards each message to the "
            + "ML Agent (through a circuit breaker, bulkhead, timeout, and limited retry) and streams its "
            + "response events back over SSE exactly as the ML Agent sent them. This backend holds no conversation state between requests; conversation "
            + "memory (if any) is owned by the ML Agent.")
public class ChatController {

  static final String SSE_EXAMPLE_NEW_POLICY =
      """
      id:0
      event:tool_call
      data:{"tool_call":{"tool_call_id":"t-1","name":"getPolicySet","args_json":"{\\"policySetId\\":\\"baseline-01\\"}"}}

      id:1
      event:tool_result
      data:{"tool_result":{"tool_call_id":"t-1","status":"STATUS_OK","ms":"42","row_count":"12"}}

      id:2
      event:chunk
      data:{"chunk":{"delta":"I recommend a new policy that sends those payments to review."}}

      id:3
      event:component
      data:{"component":{"policy_recommendation":{"change_type":"CHANGE_TYPE_NEW","title":"Review high-value mobile payments","description":"Review mobile payments over 5000.00.","rationale":"High-value mobile payments have elevated fraud risk.","policy":{"channels":["MOBILE"],"event_types":["PAYMENT"],"condition_groups":[{"join":"JOIN_ALL","conditions":[{"fact":"transaction.amount","fact_display_name":"transaction.amount","operator":"GREATER_THAN","operator_display_name":"Greater than","value":"5000.00"}]}],"action":{"type":"REVIEW","display_name":"Review"}}}}}

      id:4
      event:chunk
      data:{"chunk":{"delta":"This adds a review step without automatically denying the payment."}}

      id:5
      event:ping
      data:{"ping":{}}

      id:6
      event:payload
      data:{"payload":{"policy_manager_answer_payload":{"recommendation":{"change_type":"CHANGE_TYPE_NEW","title":"Review high-value mobile payments from new devices","description":"Review mobile payments over 5000.00 from a device first seen 0 to 2 days ago, when the payee country is high-risk or the device has no fingerprint.","rationale":"Most missed fraud in the period came from payments matching this pattern.","policy":{"channels":["MOBILE"],"event_types":["PAYMENT"],"condition_groups":[{"join":"JOIN_ALL","conditions":[{"fact":"transaction.amount","fact_display_name":"transaction.amount","operator":"GREATER_THAN","operator_display_name":"Greater than","value":"5000.00"},{"fact":"device.ageDays","fact_display_name":"device.ageDays","operator":"BETWEEN","operator_display_name":"Between","range":{"lower":"0","upper":"2"}}]},{"join":"JOIN_ANY","conditions":[{"fact":"payee.country","fact_display_name":"payee.country","operator":"WITHIN","operator_display_name":"Within","list_name":"high-risk-countries"},{"fact":"device.fingerprint","fact_display_name":"device.fingerprint","operator":"EMPTY","operator_display_name":"Is Empty","is_empty":true}]}],"action":{"type":"REVIEW","display_name":"Review"}}}}}}

      id:7
      event:done
      data:{"done":{"stop_reason":"STOP_REASON_COMPLETED","latency_ms":"1800","tokens_in":"12","tokens_out":"140"}}
      """;

  static final String SSE_EXAMPLE_NO_CHANGE =
      """
      id:0
      event:chunk
      data:{"chunk":{"delta":"The current policy set already covers that pattern. I do not recommend a change."}}

      id:1
      event:component
      data:{"component":{"policy_recommendation":{"change_type":"CHANGE_TYPE_NO_CHANGE","title":"","description":"","rationale":"The existing policies already send these payments to review."}}}

      id:2
      event:chunk
      data:{"chunk":{"delta":"A new policy would duplicate the existing coverage."}}

      id:3
      event:payload
      data:{"payload":{"policy_manager_answer_payload":{"recommendation":{"change_type":"CHANGE_TYPE_NO_CHANGE","title":"","description":"","rationale":"The existing policies already send these payments to review."}}}}

      id:4
      event:done
      data:{"done":{"stop_reason":"STOP_REASON_COMPLETED","latency_ms":"900","tokens_in":"10","tokens_out":"40"}}
      """;

  static final String SSE_EXAMPLE_NO_PAYLOAD =
      """
      id:0
      event:chunk
      data:{"chunk":{"delta":"Which policy set should I analyze?"}}

      id:1
      event:done
      data:{"done":{"stop_reason":"STOP_REASON_COMPLETED","latency_ms":"600","tokens_in":"8","tokens_out":"20"}}
      """;

  static final String SSE_EXAMPLE_AGENT_ERROR =
      """
      id:0
      event:error
      data:{"error":{"code":"ERROR_CODE_DATA_UNAVAILABLE","retryable":true}}
      """;

  static final String SSE_EXAMPLE_SERVICE_ERROR =
      """
      id:0
      event:service_error
      data:{"messageId":"5b1e...","errorCode":"ML_AGENT_TIMEOUT","errorMessage":"The AI agent did not respond in time.","timestamp":"2026-09-23T10:15:30Z"}
      """;

  private final ChatOrchestrationService chatOrchestrationService;
  private final RequestContextResolver requestContextResolver;

  public ChatController(
      ChatOrchestrationService chatOrchestrationService,
      RequestContextResolver requestContextResolver) {
    this.chatOrchestrationService = chatOrchestrationService;
    this.requestContextResolver = requestContextResolver;
  }

  @PostMapping(value = ApiPaths.CHAT_MESSAGES, produces = MediaType.TEXT_EVENT_STREAM_VALUE)
  @Operation(
      summary = "Send a chat message and stream the ML Agent's response over SSE",
      description =
          """
                    Stateless pass-through: this endpoint validates the request, forwards it to \
                    the ML Agent (through a circuit breaker, bulkhead, timeout, and limited retry — \
                    see the architecture doc), and streams the response back. It does not store the \
                    message, the response, or any conversation history — nothing here persists \
                    between requests.

                    The `X-Tenant-Id` request header and the body's `message` are required; the \
                    `X-Org-Id` header, `operatorId`, `policyContext`, `effort`, `requestId` and \
                    `history` are optional. Every field the ML Agent asks for comes from this body \
                    and is forwarded as-is: `operatorId` becomes `operator_id`, \
                    `policyContext.policySetId` becomes `policy_context.policy_set_id`, and `effort` \
                    (EFFORT_UNSPECIFIED, EFFORT_MEDIUM, EFFORT_HIGH, EFFORT_PRO — omit for the agent's \
                    default model) becomes `effort`. The ML Agent's contract has no \
                    conversation/continuation identifier at all — `history` is the sole resumption \
                    mechanism: omit it to start a new conversation, or resend the full transcript \
                    (oldest turn first) to continue one. `requestId` is an optional caller-generated \
                    identifier forwarded for tracing/correlation only (not deduplicated anywhere). \
                    The caller — not this backend — is responsible for remembering and resending \
                    `history`.

                    SSE event contract — the ML Agent's (`ChatAgent.AskPolicyManager`) response, \
                    forwarded as-is. This backend does not rename events or fields, reshape \
                    payloads, or add its own wrapper. For every ML Agent `AnswerEvent`:
                    - `event:` is the name of the `AnswerEvent` oneof field that is set — one of \
                    `chunk`, `tool_call`, `tool_result`, `payload`, `done`, `error`, `ping`, `component`.
                    - `data:` is that whole `AnswerEvent` as canonical proto3 JSON, with the \
                    original `.proto` field names and nesting (see `src/main/proto/**/*.proto`): e.g. \
                    `{"tool_call":{"tool_call_id":"t-1","name":"getPolicySet","args_json":"{...}"}}`. \
                    Enums are their proto names (`STATUS_OK`, `CHANGE_TYPE_NEW`, `JOIN_ALL`), fields \
                    at their default value are still present, and `int64` fields (`ms`, `row_count`, \
                    `latency_ms`, `tokens_in`, `tokens_out`) are JSON strings, per the proto3 JSON \
                    mapping. Absent messages (`recommendation`, `policy`, `simulation`) are omitted \
                    rather than sent empty, and of a condition's `operand` only the one value that \
                    is set appears.
                    - `id:` is a 0-based frame counter added by this backend (SSE transport only).

                    Events arrive in the order the ML Agent produced them. The ML Agent's own \
                    contract rules apply unchanged: consecutive `chunk` events form one text block; \
                    `payload` may arrive at any point; `done` and `error` are terminal; `ping` is a \
                    keepalive with no content; clients must ignore event names they don't recognise. \
                    Zero or more `component` events may arrive between chunks; render each \
                    `component.policy_recommendation` where it arrives, using the same recommendation \
                    structure as the payload below. Any non-chunk event closes the current text \
                    block. Components with an unset or unrecognised inner oneof are ignored by this \
                    backend. A terminal agent `error` voids all previously received text, payload \
                    and components for the turn. \
                    The natural-language answer streams through `chunk`. A `payload` \
                    (`policy_manager_answer_payload`) is sent only by a turn that makes a \
                    recommendation — a turn that answers a question or asks for more information \
                    has none. Its `recommendation` carries `change_type` (CHANGE_TYPE_NEW or \
                    CHANGE_TYPE_NO_CHANGE), `title`, `description`, `rationale` and, for NEW only, the \
                    structured `policy`: `channels`, `event_types`, `condition_groups` (every group \
                    must hold; each group's `join` is JOIN_ALL or JOIN_ANY over its `conditions`) and \
                    `action` (`type`, `display_name`). Each condition has `fact`, \
                    `fact_display_name`, `operator`, `operator_display_name` and exactly one operand: \
                    `value`, `range` (`lower`/`upper`), `list_name`, `other_fact` or `is_empty`. \
                    `simulation` is never set yet. The ML Agent's `error` event (a model-level \
                    failure: `code`, `retryable`) is forwarded like any other event, never translated.

                    The one event this backend adds: `service_error` — \
                    { messageId, errorCode, errorMessage, timestamp } — sent (terminal) only when a \
                    failure produced no ML Agent event of its own: the agent could not be reached, \
                    timed out, or rejected the call at the transport level, or this backend's own \
                    circuit breaker/bulkhead/validation stopped it. `errorCode` is one of \
                    ML_AGENT_TIMEOUT, ML_AGENT_UNAVAILABLE, ML_AGENT_ERROR, NOT_FOUND, \
                    VALIDATION_ERROR, CONCURRENCY_LIMIT_REACHED (bulkhead full or circuit breaker \
                    open), INTERNAL_ERROR. Because the HTTP status is already committed to 200 by \
                    then, these always arrive on this same stream, never as a different HTTP status.

                    For local testing, the mock ML Agent recognizes these keywords anywhere in \
                    `message`: `trigger:slow`, `trigger:timeout`, `trigger:error`, `trigger:empty`, \
                    `trigger:rejected`, `trigger:agent-error`, `trigger:no-change` (a NO_CHANGE \
                    payload), and `trigger:needs-input` / `trigger:answer` (text only, no payload). \
                    Any other message gets a CHANGE_TYPE_NEW recommendation with a structured policy.

                    Swagger UI's "Try it out" does not render a live SSE stream well (it waits \
                    for the connection to end, then shows the buffered body). To watch events \
                    arrive in real time, use curl instead:

                    ```
                    curl -N -X POST "http://localhost:8081/back-office-ai-pm/api/v1/chat/messages" \\
                      -H "Content-Type: application/json" \\
                      -H "Accept: text/event-stream" \\
                      -H "X-User-Id: analyst-1" \\
                      -H "X-Tenant-Id: tenant-123" \\
                      -H "X-Org-Id: org-123" \\
                      -d '{"operatorId":"analyst-1","message":"Recommend a policy for missed fraud and compare it with our current policies.","policyContext":{"policySetId":"baseline-01"},"effort":"EFFORT_HIGH"}'
                    ```
                    """)
  @ApiResponse(
      responseCode = "200",
      description =
          "SSE stream of the ML Agent's AnswerEvents, forwarded as-is (plus `service_error` for "
              + "backend/transport failures)",
      content =
          @Content(
              mediaType = MediaType.TEXT_EVENT_STREAM_VALUE,
              schema = @Schema(type = "string"),
              examples = {
                @ExampleObject(
                    name = "New policy",
                    summary =
                        "tool trace, streamed text with an inline recommendation component,"
                            + " CHANGE_TYPE_NEW payload with the policy, done",
                    value = SSE_EXAMPLE_NEW_POLICY),
                @ExampleObject(
                    name = "No change",
                    summary = "CHANGE_TYPE_NO_CHANGE payload: rationale only, no policy",
                    value = SSE_EXAMPLE_NO_CHANGE),
                @ExampleObject(
                    name = "Answer or question back",
                    summary = "no recommendation: text only, no payload event",
                    value = SSE_EXAMPLE_NO_PAYLOAD),
                @ExampleObject(
                    name = "ML Agent error event",
                    summary = "the agent's own model-level error, forwarded untouched",
                    value = SSE_EXAMPLE_AGENT_ERROR),
                @ExampleObject(
                    name = "Backend/transport failure",
                    summary = "no agent event to forward, so this backend emits service_error",
                    value = SSE_EXAMPLE_SERVICE_ERROR)
              }))
  @ApiResponse(
      responseCode = "400",
      description =
          "Validation error (e.g. blank/missing X-Tenant-Id or message, or an oversized"
              + " field)",
      content = @Content(schema = @Schema(implementation = ErrorResponse.class)))
  public Flux<ServerSentEvent<Object>> sendMessage(
      @RequestBody @Valid ChatRequest request, ServerWebExchange exchange) {
    RequestContext context = requestContextResolver.resolve(exchange);
    return chatOrchestrationService.streamMessage(context, request);
  }
}
