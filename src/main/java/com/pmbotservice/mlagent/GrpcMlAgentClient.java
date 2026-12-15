package com.pmbotservice.mlagent;

import com.cmbotservice.mlagent.grpc.v1.AgentRequestContext;
import com.cmbotservice.mlagent.grpc.v1.AnswerComponent;
import com.cmbotservice.mlagent.grpc.v1.AnswerEvent;
import com.cmbotservice.mlagent.grpc.v1.AnswerPayload;
import com.cmbotservice.mlagent.grpc.v1.AskPolicyManagerRequest;
import com.cmbotservice.mlagent.grpc.v1.ChatAgentGrpc;
import com.cmbotservice.mlagent.grpc.v1.ConversationTurn;
import com.google.protobuf.InvalidProtocolBufferException;
import com.google.protobuf.util.JsonFormat;
import com.pmbotservice.common.ErrorCode;
import com.pmbotservice.common.LogSanitizer;
import com.pmbotservice.common.MlAgentCommunicationException;
import com.pmbotservice.common.MlAgentRejectedException;
import com.pmbotservice.common.MlAgentUnavailableException;
import com.pmbotservice.config.MlAgentProperties;
import io.grpc.Status;
import io.grpc.stub.ClientCallStreamObserver;
import io.grpc.stub.ClientResponseObserver;
import java.util.concurrent.atomic.AtomicReference;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;
import reactor.core.publisher.Flux;
import reactor.core.publisher.FluxSink;

/**
 * Real {@link MlAgentClient} implementation: calls Thoughtful Labs' ML Agent over gRPC's
 * server-streaming {@code ChatAgent.AskPolicyManager} RPC (see {@code
 * src/main/proto/orchestrator/v1/chat_agent.proto}) and relays its {@link AnswerEvent}s exactly as
 * received — every event type (<code>chunk</code>, <code>tool_call</code>, <code>tool_result</code>
 * , <code>payload
 * </code>, <code>done</code>, <code>error</code>, <code>ping</code>, <code>component</code>) and
 * every field, with no translation into a backend-owned model. Never buffers the response — no
 * {@code collectList()}/{@code .block()}, just a straight {@code Flux}.
 *
 * <p>Events are withheld when their {@code event} oneof is unset — an arm this build's generated
 * code doesn't know yet, or an empty message. Per the contract, "Clients MUST ignore events whose
 * `event` oneof is unset or unrecognised and continue reading the stream", and there is nothing
 * recognisable left in it to forward. Components whose inner {@code component} oneof is unset or
 * unrecognised are also ignored, as required by the contract. Everything else is only
 * <i>observed</i> here (debug/warn logging), never altered.
 *
 * <p>grpc-java's generated async stub is callback-based ({@code StreamObserver}), not {@code
 * Flux}-based — {@link #grpcEventFlux} bridges the two manually via {@code Flux.create} plus
 * grpc-java's own manual flow-control API ({@code disableAutoRequestWithInitial(0)}/{@code
 * request(n)}), giving real backpressure without pulling in a third-party reactive-grpc codegen
 * plugin.
 *
 * <p>No client-side gRPC deadline is set here: {@code ChatOrchestrationService}'s existing
 * first-response/idle {@code .timeout()} operator is the one timeout authority, client-agnostic — a
 * second, competing deadline at this layer would just be a redundant knob.
 *
 * <p><b>Authentication:</b> when the request carries a non-blank {@code accessToken}, it is sent as
 * {@code authorization: Bearer ****} call metadata via per-call {@link BearerTokenCallCredentials}
 * — never in the protobuf request. Additionally, when {@code
 * ml-agent.send-harness-auth-token-enabled} is true and a Harness gRPC auth token is configured, it
 * is also sent as {@code authorization: Bearer ****} metadata. If both tokens are present, the
 * Harness token takes precedence. Otherwise, e.g. in {@code chatbot.security.mode: NONE} with the
 * feature disabled, no {@code authorization} header is sent at all, exactly as before. The shared
 * {@link #chatAgentStub} is never modified: {@code withCallCredentials} returns a new stub for that
 * one call, so tokens can't cross between concurrent requests.
 *
 * <p>Selected via {@code ml-agent.mode: grpc}; {@link MockMlAgentClient} steps aside automatically
 * ({@code @ConditionalOnProperty} on both, never a runtime check here).
 */
@Component
@ConditionalOnProperty(prefix = "ml-agent", name = "mode", havingValue = "grpc")
@Slf4j
public class GrpcMlAgentClient implements MlAgentClient {

  private static final JsonFormat.Printer REQUEST_PRINTER =
      JsonFormat.printer()
          .preservingProtoFieldNames()
          .alwaysPrintFieldsWithNoPresence()
          .omittingInsignificantWhitespace();

  private final ChatAgentGrpc.ChatAgentStub chatAgentStub;
  private final MlAgentProperties mlAgentProperties;

  public GrpcMlAgentClient(
      ChatAgentGrpc.ChatAgentStub chatAgentStub, MlAgentProperties mlAgentProperties) {
    this.chatAgentStub = chatAgentStub;
    this.mlAgentProperties = mlAgentProperties;
  }

  @Override
  public Flux<AnswerEvent> streamResponse(MlAgentRequest request) {
    AskPolicyManagerRequest protoRequest = toProtoRequest(request);
    return Flux.defer(
            () -> {
              boolean accessTokenPresent = hasText(request.accessToken());
              boolean harnessTokenEnabled = mlAgentProperties.sendHarnessAuthTokenEnabled();
              boolean harnessTokenPresent =
                  harnessTokenEnabled && hasText(mlAgentProperties.harnessGrpcAuthToken());
              log.info(
                  "GRPC_CALL_STARTED messageId={} rpc=ChatAgent/AskPolicyManager target={}"
                      + " historyTurns={} promptLength={} policyContextPresent={}"
                      + " accessTokenPresent={} harnessAuthTokenPresent={}",
                  request.messageId(),
                  chatAgentStub.getChannel().authority(),
                  protoRequest.getHistoryCount(),
                  protoRequest.getPrompt().length(),
                  protoRequest.hasPolicyContext(),
                  accessTokenPresent,
                  harnessTokenPresent);
              log.info(
                  "GRPC_CALL_REQUEST messageId={} authorization={} request={}",
                  request.messageId(),
                  harnessTokenPresent
                      ? "Bearer "
                          + LogSanitizer.maskSecret(mlAgentProperties.harnessGrpcAuthToken())
                      : accessTokenPresent
                          ? "Bearer " + LogSanitizer.maskSecret(request.accessToken())
                          : "<none>",
                  toJson(protoRequest));
              ChatAgentGrpc.ChatAgentStub stub =
                  (accessTokenPresent || harnessTokenPresent)
                      ? chatAgentStub.withCallCredentials(
                          new BearerTokenCallCredentials(
                              accessTokenPresent ? request.accessToken() : null,
                              harnessTokenPresent
                                  ? mlAgentProperties.harnessGrpcAuthToken()
                                  : null))
                      : chatAgentStub;
              return grpcEventFlux(stub, protoRequest);
            })
        .filter(GrpcMlAgentClient::isForwardable)
        .doOnComplete(
            () ->
                log.info(
                    "GRPC_CALL_COMPLETED messageId={} target={} status=OK",
                    request.messageId(),
                    chatAgentStub.getChannel().authority()))
        .onErrorMap(io.grpc.StatusRuntimeException.class, ex -> mapStatus(request.messageId(), ex));
  }

  /**
   * Bridges grpc-java's callback-based async stub into a cold, backpressure-respecting {@code
   * Flux}: nothing is sent to the wire until subscribed ({@code stub.askPolicyManager(...)} runs
   * inside the {@code Flux.create} lambda), downstream demand is translated into {@code
   * ClientCallStreamObserver#request(int)} calls, and cancellation (a client disconnect propagating
   * down from {@code ChatOrchestrationService}) calls {@code ClientCallStreamObserver#cancel(...)}
   * to actually stop the server-side call.
   */
  private static Flux<AnswerEvent> grpcEventFlux(
      ChatAgentGrpc.ChatAgentStub stub, AskPolicyManagerRequest protoRequest) {
    return Flux.create(
        sink -> {
          AtomicReference<ClientCallStreamObserver<AskPolicyManagerRequest>> callStreamRef =
              new AtomicReference<>();
          ClientResponseObserver<AskPolicyManagerRequest, AnswerEvent> observer =
              new ClientResponseObserver<>() {
                @Override
                public void beforeStart(
                    ClientCallStreamObserver<AskPolicyManagerRequest> callStream) {
                  // Only disable auto flow control and stash the reference here — grpc-java
                  // forbids calling request()/cancel() before the call has actually started,
                  // and beforeStart() runs synchronously *before* start(). Wiring sink.onRequest
                  // here would invoke it immediately (Reactor requests unbounded demand as soon
                  // as it's registered), calling request() too early and failing with
                  // "IllegalStateException: Not started".
                  //
                  // Zero initial requests, not disableAutoInboundFlowControl(): that one is
                  // disableAutoRequestWithInitial(1), i.e. gRPC auto-requests one message
                  // on top of every request(n) forwarded from Reactor below. The agent can
                  // then deliver one event more than downstream asked for, which
                  // OverflowStrategy.ERROR rejects with OverflowException whenever demand
                  // is bounded (as it is for the SSE writer) and the agent sends a burst.
                  // With 0, gRPC delivers exactly what Reactor requests.
                  callStream.disableAutoRequestWithInitial(0);
                  callStreamRef.set(callStream);
                }

                @Override
                public void onNext(AnswerEvent event) {
                  sink.next(event);
                }

                @Override
                public void onError(Throwable t) {
                  sink.error(t);
                }

                @Override
                public void onCompleted() {
                  sink.complete();
                }
              };
          stub.askPolicyManager(protoRequest, observer);
          // stub.askPolicyManager(...) has now returned, meaning start() has already run
          // (grpc-java calls it synchronously as part of this method) — request()/cancel() are
          // safe from here on.
          ClientCallStreamObserver<AskPolicyManagerRequest> callStream = callStreamRef.get();
          sink.onRequest(
              n -> callStream.request(n >= Integer.MAX_VALUE ? Integer.MAX_VALUE : (int) n));
          sink.onCancel(() -> callStream.cancel("Downstream cancelled", null));
        },
        FluxSink.OverflowStrategy.ERROR);
  }

  /**
   * Decides only whether an event is forwarded at all — never what it contains. Per-event INFO
   * logging lives in {@code ChatOrchestrationServiceImpl}, shared by every {@link MlAgentClient};
   * this class only warns about contract anomalies it can see on the wire.
   */
  private static boolean isForwardable(AnswerEvent event) {
    if (event.getEventCase() == AnswerEvent.EventCase.EVENT_NOT_SET) {
      log.warn(
          "GRPC_EVENT_IGNORED reason=AnswerEvent has no recognised event set (empty, or an event"
              + " type newer than this build's .proto) — skipped per contract");
      return false;
    }
    if (event.getEventCase() == AnswerEvent.EventCase.PAYLOAD) {
      warnOnPayloadContractViolations(event.getPayload());
    }
    if (event.getEventCase() == AnswerEvent.EventCase.COMPONENT
        && event.getComponent().getComponentCase()
            == AnswerComponent.ComponentCase.COMPONENT_NOT_SET) {
      log.warn(
          "GRPC_EVENT_IGNORED reason=AnswerComponent has no recognised component set (empty, or a"
              + " component type newer than this build's .proto) — skipped per contract");
      return false;
    }
    return true;
  }

  private static void warnOnPayloadContractViolations(AnswerPayload payload) {
    if (payload.getPayloadCase() != AnswerPayload.PayloadCase.POLICY_MANAGER_ANSWER_PAYLOAD) {
      log.warn(
          "GRPC_PAYLOAD_CONTRACT_VIOLATION reason=no recognised payload arm set — forwarding"
              + " as-is");
    }
  }

  /**
   * gRPC-level rejections/failures — the direct analog of the old HTTP integration's pre-stream
   * 401/403/404/422/429/503 status mapping, just keyed off {@link Status.Code} instead of an HTTP
   * status.
   */
  private Throwable mapStatus(String messageId, io.grpc.StatusRuntimeException ex) {
    Status.Code code = ex.getStatus().getCode();
    // The gRPC status is the ML Agent's (or the channel's) own verdict — log it verbatim,
    // with its description and root cause, before it is mapped to our exception types.
    log.error(
        "GRPC_CALL_FAILED messageId={} target={} status={} description='{}' cause=[{}]",
        messageId,
        chatAgentStub.getChannel().authority(),
        code,
        ex.getStatus().getDescription(),
        ex.getCause() == null ? "none" : LogSanitizer.causeChain(ex.getCause()));
    return switch (code) {
      case UNAVAILABLE, UNKNOWN ->
          new MlAgentUnavailableException("Could not reach the ML Agent", ex);
      case RESOURCE_EXHAUSTED ->
          new MlAgentCommunicationException(
              "ML Agent is temporarily unavailable (status " + code + ")", ex);
      case UNAUTHENTICATED, PERMISSION_DENIED ->
          new MlAgentRejectedException(
              ErrorCode.INTERNAL_ERROR, "The ML Agent rejected our credentials or tenant access");
      case NOT_FOUND ->
          new MlAgentRejectedException(
              ErrorCode.NOT_FOUND, "Requested resource not found in that tenant");
      case INVALID_ARGUMENT ->
          new MlAgentRejectedException(
              ErrorCode.VALIDATION_ERROR, "Malformed request or missing required context");
      default ->
          new MlAgentCommunicationException("ML Agent returned an unexpected status " + code, ex);
    };
  }

  /**
   * The exact {@code AskPolicyManagerRequest} put on the wire, as proto3 JSON with the original
   * {@code .proto} field names and default-valued fields included, so the log shows every key sent.
   * The access token is never part of this message (it travels as call metadata).
   */
  private static String toJson(AskPolicyManagerRequest protoRequest) {
    try {
      return REQUEST_PRINTER.print(protoRequest);
    } catch (InvalidProtocolBufferException ex) {
      return "<unprintable: " + ex.getMessage() + ">";
    }
  }

  private static boolean hasText(String value) {
    return value != null && !value.isBlank();
  }

  private static AskPolicyManagerRequest toProtoRequest(MlAgentRequest request) {
    AgentRequestContext requestContext =
        AgentRequestContext.newBuilder()
            .setTenant(request.tenantId())
            .setOrganization(request.organization() == null ? "" : request.organization())
            .setAgentSessionId(request.requestId() == null ? "" : request.requestId())
            .setRequestId(request.correlationId() == null ? "" : request.correlationId())
            .build();

    AskPolicyManagerRequest.Builder builder =
        AskPolicyManagerRequest.newBuilder()
            .setRequestContext(requestContext)
            .setPrompt(request.message());
    if (request.operatorId() != null) {
      builder.setOperatorId(request.operatorId());
    }

    if (request.history() != null) {
      request.history().forEach(turn -> builder.addHistory(toConversationTurn(turn)));
    }
    if (request.policyContext() != null) {
      builder.setPolicyContext(toPolicyContext(request.policyContext()));
    }
    if (request.effort() != null) {
      builder.setEffort(AskPolicyManagerRequest.Effort.valueOf(request.effort()));
    }
    return builder.build();
  }

  /** {@code null} {@code policySetId} is simply not set (left as the proto3 default {@code ""}). */
  private static AskPolicyManagerRequest.PolicyContext toPolicyContext(
      MlAgentRequest.PolicyContext policyContext) {
    AskPolicyManagerRequest.PolicyContext.Builder builder =
        AskPolicyManagerRequest.PolicyContext.newBuilder();
    if (policyContext.policySetId() != null) {
      builder.setPolicySetId(policyContext.policySetId());
    }
    return builder.build();
  }

  /**
   * The wire contract's {@code ConversationTurn} is a {@code user}/{@code agent} oneof rather than
   * this backend's own {@code role}/{@code content} shape — {@code role} is assumed "user" vs.
   * anything else meaning the agent's own prior turn, matching {@code MlAgentRequest.HistoryTurn}'s
   * existing assumption. {@code content} is optional; a {@code null} one is sent as {@code ""}
   * (proto3 strings have no null, and the setters reject it).
   */
  private static ConversationTurn toConversationTurn(MlAgentRequest.HistoryTurn turn) {
    ConversationTurn.Builder builder = ConversationTurn.newBuilder();
    String content = turn.content() == null ? "" : turn.content();
    if ("user".equalsIgnoreCase(turn.role())) {
      builder.setUser(ConversationTurn.UserTurn.newBuilder().setPrompt(content));
    } else {
      builder.setAgent(ConversationTurn.AgentTurn.newBuilder().setText(content));
    }
    return builder.build();
  }
}
