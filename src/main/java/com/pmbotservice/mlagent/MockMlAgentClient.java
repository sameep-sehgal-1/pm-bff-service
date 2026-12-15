package com.pmbotservice.mlagent;

import com.cmbotservice.mlagent.grpc.v1.AnswerComponent;
import com.cmbotservice.mlagent.grpc.v1.AnswerEvent;
import com.cmbotservice.mlagent.grpc.v1.AnswerPayload;
import com.cmbotservice.mlagent.grpc.v1.Chunk;
import com.cmbotservice.mlagent.grpc.v1.Condition;
import com.cmbotservice.mlagent.grpc.v1.ConditionGroup;
import com.cmbotservice.mlagent.grpc.v1.Done;
import com.cmbotservice.mlagent.grpc.v1.Error;
import com.cmbotservice.mlagent.grpc.v1.PolicyAction;
import com.cmbotservice.mlagent.grpc.v1.PolicyManagerAnswerPayload;
import com.cmbotservice.mlagent.grpc.v1.PolicyManagerAnswerPayload.PolicyRecommendation;
import com.cmbotservice.mlagent.grpc.v1.PolicyManagerAnswerPayload.PolicyRecommendation.ChangeType;
import com.cmbotservice.mlagent.grpc.v1.ProposedPolicy;
import com.cmbotservice.mlagent.grpc.v1.ToolCall;
import com.cmbotservice.mlagent.grpc.v1.ToolResult;
import com.cmbotservice.mlagent.grpc.v1.ValueRange;
import com.pmbotservice.common.ErrorCode;
import com.pmbotservice.common.MlAgentCommunicationException;
import com.pmbotservice.common.MlAgentRejectedException;
import java.time.Duration;
import java.util.List;
import java.util.UUID;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;

/**
 * Stand-in for the real ML Agent, used until the ML team's API is available.
 *
 * <p>Fully reactive and cold: nothing runs — no thread, no timer — until the returned {@code Flux}
 * is subscribed, and cancelling that subscription (e.g. the orchestrator's timeout firing, or a
 * client disconnect) stops everything downstream of it for free via Reactor's own cancellation
 * propagation. Behavior is selected via {@link MockScenario} keywords in the message text so every
 * failure mode the real integration must handle is reachable from Swagger/curl with plain text,
 * without polluting the request contract with mock-only fields.
 *
 * <p>Emits the real contract's own {@link AnswerEvent} messages — the exact type {@code
 * GrpcMlAgentClient} relays — so what the frontend receives in mock mode is the shape it will
 * receive from the real agent: a {@code tool_call}/{@code tool_result} trace, {@code chunk} events,
 * then {@code done}. Recommendation turns also emit an inline {@code component} after the first
 * text chunk, followed by more text. Per the contract, a {@code payload} ({@code
 * PolicyManagerAnswerPayload}) is sent only by a turn that makes a recommendation: by default a
 * {@code CHANGE_TYPE_NEW} recommendation with a structured {@link ProposedPolicy} that exercises
 * every operand kind, {@code trigger:no-change} a {@code CHANGE_TYPE_NO_CHANGE} one, while {@code
 * trigger:needs-input} and {@code trigger:answer} send no payload at all. {@code simulation} is
 * never set, as the contract says. The tool call echoes the request's {@code policySetId};
 * everything else is a labeled mock fixture. Transport failures ({@code trigger:error}/{@code
 * trigger:rejected}) are {@code Flux} errors, exactly as {@code GrpcMlAgentClient} surfaces a gRPC
 * status; {@code trigger:agent-error} instead emits the agent's own model-level {@code error}
 * event.
 *
 * <p>Active whenever {@code ml-agent.mode} is {@code mock} (the default).
 */
@Component
@ConditionalOnProperty(
    prefix = "ml-agent",
    name = "mode",
    havingValue = "mock",
    matchIfMissing = true)
@Slf4j
public class MockMlAgentClient implements MlAgentClient {

  private static final String POLICY_SET_ID = "mock-policy-set-01";

  private static final String NEW_POLICY_RESPONSE =
      "Missed fraud in the selected period clusters on high-value mobile payments from devices "
          + "first seen within the last two days. None of the current policies covers that "
          + "combination. I recommend a new policy that sends those payments to review.";

  private static final String NO_CHANGE_RESPONSE =
      "The current policy set already covers the missed-fraud pattern you described. I do not "
          + "recommend a change.";

  private static final String NEEDS_INPUT_RESPONSE =
      "Which policy set should I analyze? I need it before I can recommend a policy.";

  private static final String ANSWER_RESPONSE =
      "The policy set has 12 active policies. Most of them apply to the WEB channel, and three "
          + "send payments to review.";

  private final Duration chunkDelay;
  private final Duration slowChunkDelay;

  public MockMlAgentClient(
      @Value("${app.mock-ml-agent.chunk-delay-ms}") long chunkDelayMs,
      @Value("${app.mock-ml-agent.slow-chunk-delay-ms}") long slowChunkDelayMs) {
    this.chunkDelay = Duration.ofMillis(chunkDelayMs);
    this.slowChunkDelay = Duration.ofMillis(slowChunkDelayMs);
    log.info(
        "ML_AGENT_MOCK_CONFIGURED ml-agent.mode=mock — no real ML Agent will be called"
            + " chunkDelayMs={} slowChunkDelayMs={}",
        chunkDelayMs,
        slowChunkDelayMs);
  }

  @Override
  public Flux<AnswerEvent> streamResponse(MlAgentRequest request) {
    MockScenario scenario = MockScenario.fromPrompt(request.message());
    log.info("MOCK_ML_AGENT_CALL_STARTED messageId={} scenario={}", request.messageId(), scenario);

    return switch (scenario) {
      case ERROR ->
          Flux.error(
              new MlAgentCommunicationException("Simulated ML Agent failure (trigger:error)"));
      case REJECTED ->
          Flux.error(
              new MlAgentRejectedException(
                  ErrorCode.NOT_FOUND,
                  "Simulated rejection: resource not found in that tenant (trigger:rejected)"));
      case AGENT_ERROR ->
          Flux.just(
              AnswerEvent.newBuilder()
                  .setError(
                      Error.newBuilder()
                          .setCode(Error.Code.ERROR_CODE_DATA_UNAVAILABLE)
                          .setRetryable(true))
                  .build());
      case EMPTY -> Flux.just(done(0, 0, 0));
      // Deliberately never emits — the orchestrator's own first-response/idle-timeout
      // operator is what ends this stream; the mock has no timer of its own.
      case TIMEOUT -> Flux.never();
      case NO_CHANGE -> streamAnswer(request, NO_CHANGE_RESPONSE, noChangePayload(), chunkDelay);
      case NEEDS_INPUT -> streamAnswer(request, NEEDS_INPUT_RESPONSE, null, chunkDelay);
      case ANSWER -> streamAnswer(request, ANSWER_RESPONSE, null, chunkDelay);
      case SLOW -> streamAnswer(request, NEW_POLICY_RESPONSE, newPolicyPayload(), slowChunkDelay);
      case SUCCESS -> streamAnswer(request, NEW_POLICY_RESPONSE, newPolicyPayload(), chunkDelay);
    };
  }

  /** Tool trace, chunks with an inline recommendation when present, optional payload, then done. */
  private Flux<AnswerEvent> streamAnswer(
      MlAgentRequest request, String text, PolicyManagerAnswerPayload payload, Duration delay) {
    List<String> sentences = splitIntoSentences(text);
    Flux<AnswerEvent> chunks =
        Flux.fromIterable(sentences)
            .delayElements(delay)
            .map(
                sentence ->
                    AnswerEvent.newBuilder()
                        .setChunk(Chunk.newBuilder().setDelta(sentence))
                        .build())
            .index()
            .concatMap(
                indexed ->
                    indexed.getT1() == 0 && payload != null
                        ? Flux.just(
                            indexed.getT2(),
                            AnswerEvent.newBuilder()
                                .setComponent(
                                    AnswerComponent.newBuilder()
                                        .setPolicyRecommendation(payload.getRecommendation()))
                                .build())
                        : Mono.just(indexed.getT2()));
    Mono<AnswerEvent> payloadEvent =
        payload == null
            ? Mono.empty()
            : Mono.just(
                AnswerEvent.newBuilder()
                    .setPayload(AnswerPayload.newBuilder().setPolicyManagerAnswerPayload(payload))
                    .build());
    long approxTokensIn = Math.max(1, text.length() / 4);
    long approxTokensOut = sentences.size() * 10L;
    long approxLatencyMs = sentences.size() * delay.toMillis();
    return Flux.concat(
        Flux.fromIterable(toolTrace(request)),
        chunks,
        payloadEvent,
        Mono.just(done(approxLatencyMs, approxTokensIn, approxTokensOut)));
  }

  private static List<AnswerEvent> toolTrace(MlAgentRequest request) {
    String toolCallId = "mock-tool-" + UUID.randomUUID().toString().substring(0, 8);
    String policySetId =
        request.policyContext() == null || request.policyContext().policySetId() == null
            ? POLICY_SET_ID
            : request.policyContext().policySetId();
    return List.of(
        AnswerEvent.newBuilder()
            .setToolCall(
                ToolCall.newBuilder()
                    .setToolCallId(toolCallId)
                    .setName("getPolicySet")
                    .setArgsJson("{\"policySetId\":\"" + policySetId + "\"}"))
            .build(),
        AnswerEvent.newBuilder()
            .setToolResult(
                ToolResult.newBuilder()
                    .setToolCallId(toolCallId)
                    .setStatus(ToolResult.Status.STATUS_OK)
                    .setMs(42)
                    .setRowCount(12))
            .build());
  }

  private static AnswerEvent done(long latencyMs, long tokensIn, long tokensOut) {
    return AnswerEvent.newBuilder()
        .setDone(
            Done.newBuilder()
                .setStopReason(Done.StopReason.STOP_REASON_COMPLETED)
                .setLatencyMs(latencyMs)
                .setTokensIn(tokensIn)
                .setTokensOut(tokensOut))
        .build();
  }

  /** A {@code CHANGE_TYPE_NEW} recommendation with a structured policy. */
  static PolicyManagerAnswerPayload newPolicyPayload() {
    return PolicyManagerAnswerPayload.newBuilder()
        .setRecommendation(
            PolicyRecommendation.newBuilder()
                .setChangeType(ChangeType.CHANGE_TYPE_NEW)
                .setTitle("Review high-value mobile payments from new devices")
                .setDescription(
                    "Review mobile and web payments over 5000.00 from a device first seen 0 to 2"
                        + " days ago, when the payee country is on the high-risk list, differs"
                        + " from the user's home country, or the device has no fingerprint.")
                .setRationale(
                    "Most missed fraud in the period came from payments matching this pattern,"
                        + " which no current policy covers.")
                .setPolicy(proposedPolicy()))
        .build();
  }

  /** A {@code CHANGE_TYPE_NO_CHANGE} recommendation: rationale only, no title, prose or policy. */
  static PolicyManagerAnswerPayload noChangePayload() {
    return PolicyManagerAnswerPayload.newBuilder()
        .setRecommendation(
            PolicyRecommendation.newBuilder()
                .setChangeType(ChangeType.CHANGE_TYPE_NO_CHANGE)
                .setRationale(
                    "The existing policies already send these payments to review; a new policy"
                        + " would duplicate them."))
        .build();
  }

  /**
   * Two groups, every operand kind once: a {@code value}, a {@code range}, a {@code list_name}, an
   * {@code other_fact} and an {@code is_empty}. Fact display names are the fact ids, as the
   * contract says the real agent sends them until it reads a fact catalog.
   */
  static ProposedPolicy proposedPolicy() {
    return ProposedPolicy.newBuilder()
        .addChannels("MOBILE")
        .addChannels("WEB")
        .addEventTypes("PAYMENT")
        .addConditionGroups(
            ConditionGroup.newBuilder()
                .setJoin(ConditionGroup.Join.JOIN_ALL)
                .addConditions(
                    condition("transaction.amount", "GREATER_THAN", "Greater than")
                        .setValue("5000.00"))
                .addConditions(
                    condition("device.ageDays", "BETWEEN", "Between")
                        .setRange(ValueRange.newBuilder().setLower("0").setUpper("2"))))
        .addConditionGroups(
            ConditionGroup.newBuilder()
                .setJoin(ConditionGroup.Join.JOIN_ANY)
                .addConditions(
                    condition("payee.country", "WITHIN", "Within")
                        .setListName("high-risk-countries"))
                .addConditions(
                    condition("payee.country", "NOT_EQUALS_FACT", "Not equal to fact")
                        .setOtherFact("user.homeCountry"))
                .addConditions(
                    condition("device.fingerprint", "EMPTY", "Is Empty").setIsEmpty(true)))
        .setAction(PolicyAction.newBuilder().setType("REVIEW").setDisplayName("Review"))
        .build();
  }

  private static Condition.Builder condition(
      String fact, String operator, String operatorDisplayName) {
    return Condition.newBuilder()
        .setFact(fact)
        .setFactDisplayName(fact)
        .setOperator(operator)
        .setOperatorDisplayName(operatorDisplayName);
  }

  private static List<String> splitIntoSentences(String text) {
    return List.of(text.split("(?<=[.?])\\s+"));
  }
}
