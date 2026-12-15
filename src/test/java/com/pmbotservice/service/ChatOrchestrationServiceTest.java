package com.pmbotservice.service;

import static org.assertj.core.api.Assertions.assertThat;

import com.cmbotservice.mlagent.grpc.v1.AnswerComponent;
import com.cmbotservice.mlagent.grpc.v1.AnswerEvent;
import com.cmbotservice.mlagent.grpc.v1.AnswerPayload;
import com.cmbotservice.mlagent.grpc.v1.Chunk;
import com.cmbotservice.mlagent.grpc.v1.Done;
import com.cmbotservice.mlagent.grpc.v1.Error;
import com.cmbotservice.mlagent.grpc.v1.Ping;
import com.cmbotservice.mlagent.grpc.v1.PolicyManagerAnswerPayload;
import com.cmbotservice.mlagent.grpc.v1.ToolCall;
import com.cmbotservice.mlagent.grpc.v1.ToolResult;
import com.pmbotservice.common.ErrorCode;
import com.pmbotservice.common.MlAgentCommunicationException;
import com.pmbotservice.common.MlAgentRejectedException;
import com.pmbotservice.common.MlAgentUnavailableException;
import com.pmbotservice.config.ChatProperties;
import com.pmbotservice.config.MlAgentProperties;
import com.pmbotservice.config.ResilienceProperties;
import com.pmbotservice.context.RequestContext;
import com.pmbotservice.mlagent.MlAgentClient;
import com.pmbotservice.mlagent.MlAgentRequest;
import com.pmbotservice.sse.ServiceErrorEvent;
import com.pmbotservice.sse.SseEvents;
import com.pmbotservice.web.dto.ChatRequest;
import com.pmbotservice.web.dto.Effort;
import com.pmbotservice.web.dto.HistoryTurn;
import com.pmbotservice.web.dto.PolicyContext;
import io.github.resilience4j.bulkhead.Bulkhead;
import io.github.resilience4j.bulkhead.BulkheadConfig;
import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import io.github.resilience4j.circuitbreaker.CircuitBreakerConfig;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import org.springframework.http.codec.ServerSentEvent;
import org.springframework.util.unit.DataSize;
import reactor.core.Disposable;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;

/**
 * Drives {@link ChatOrchestrationServiceImpl} (via its {@link ChatOrchestrationService} contract)
 * directly against small, purpose-built resilience4j instances and stub {@link MlAgentClient}s — no
 * Spring context needed — to verify the resilience composition (retry classification, circuit
 * breaker, bulkhead, total-deadline) without waiting on real-world timeouts or relying on {@code
 * Thread.sleep} for correctness.
 */
class ChatOrchestrationServiceTest {

  private static final AnswerEvent CHUNK =
      AnswerEvent.newBuilder().setChunk(Chunk.newBuilder().setDelta("chunk")).build();

  private static final AnswerEvent DONE =
      AnswerEvent.newBuilder()
          .setDone(Done.newBuilder().setStopReason(Done.StopReason.STOP_REASON_COMPLETED))
          .build();

  private final ChatMetrics metrics = new ChatMetrics(new SimpleMeterRegistry());

  private final MlAgentProperties mlAgentProperties =
      new MlAgentProperties(
          "mock",
          "localhost",
          9090,
          Duration.ofMillis(300),
          Duration.ofMillis(300),
          DataSize.ofKilobytes(256),
          false,
          null);

  private ChatOrchestrationService newService(
      CircuitBreaker cb,
      Bulkhead bh,
      int maxRetryAttempts,
      ChatProperties chatProperties,
      MlAgentClient client) {
    return newService(cb, bh, maxRetryAttempts, chatProperties, client, true);
  }

  private ChatOrchestrationService newService(
      CircuitBreaker cb,
      Bulkhead bh,
      int maxRetryAttempts,
      ChatProperties chatProperties,
      MlAgentClient client,
      boolean circuitBreakerEnabled) {
    ResilienceProperties resilienceProperties =
        new ResilienceProperties(
            new ResilienceProperties.CircuitBreaker(
                circuitBreakerEnabled, 50f, 10, Duration.ofSeconds(30), 2, 5),
            new ResilienceProperties.Bulkhead(50, Duration.ZERO),
            new ResilienceProperties.Retry(
                maxRetryAttempts, Duration.ofMillis(1), Duration.ofMillis(10), 0.1));
    return new ChatOrchestrationServiceImpl(
        client, cb, bh, metrics, mlAgentProperties, resilienceProperties, chatProperties);
  }

  private static RequestContext context() {
    return new RequestContext("tenant-1", "org-1", "analyst-1", "corr-1", null);
  }

  private static ChatRequest chatRequest(String message) {
    return new ChatRequest(null, "req-1", null, null, null, message);
  }

  private static ChatProperties defaultChatProperties() {
    return new ChatProperties(4000, Duration.ofSeconds(10));
  }

  @Test
  void inlineComponents_areRelayedInOrder_withFrameIds_andAgentErrorUnchanged() {
    AnswerEvent component =
        AnswerEvent.newBuilder()
            .setComponent(
                AnswerComponent.newBuilder()
                    .setPolicyRecommendation(
                        PolicyManagerAnswerPayload.PolicyRecommendation.newBuilder()
                            .setChangeType(
                                PolicyManagerAnswerPayload.PolicyRecommendation.ChangeType
                                    .CHANGE_TYPE_NO_CHANGE)
                            .setRationale("Current policies cover this.")))
            .build();
    AnswerEvent error =
        AnswerEvent.newBuilder()
            .setError(Error.newBuilder().setCode(Error.Code.ERROR_CODE_INTERNAL))
            .build();
    List<AnswerEvent> sent = List.of(CHUNK, component, CHUNK, component, error);
    ChatOrchestrationService service =
        newService(
            CircuitBreaker.ofDefaults("components"),
            Bulkhead.ofDefaults("components"),
            0,
            defaultChatProperties(),
            request -> Flux.fromIterable(sent));

    List<ServerSentEvent<Object>> events =
        service
            .streamMessage(context(), chatRequest("hello"))
            .collectList()
            .block(Duration.ofSeconds(5));

    assertThat(events).hasSize(sent.size());
    for (int i = 0; i < sent.size(); i++) {
      assertThat(events.get(i).id()).isEqualTo(String.valueOf(i));
      assertThat(events.get(i).event()).isEqualTo(SseEvents.eventName(sent.get(i)));
      assertThat(events.get(i).data()).isEqualTo(SseEvents.toJson(sent.get(i)));
    }
  }

  @Test
  void retriesBeforeFirstEvent_whenFailureIsTransientAndNothingHasStreamedYet() {
    AtomicInteger attempts = new AtomicInteger();
    // Flux.defer is essential here: streamResponse() is called exactly once per
    // logical request (see ChatOrchestrationServiceImpl#callMlAgent) — it's retryWhen
    // re-subscribing to the returned Flux that models a "retry", so the stub's
    // branching must be re-evaluated per subscription, not per call, to behave
    // differently on each attempt.
    MlAgentClient flakyThenSucceeds =
        request ->
            Flux.defer(
                () ->
                    attempts.incrementAndGet() < 3
                        ? Flux.error(
                            new MlAgentUnavailableException("transient connection failure"))
                        : Flux.just(DONE));
    ChatOrchestrationService service =
        newService(
            CircuitBreaker.ofDefaults("t1"),
            Bulkhead.ofDefaults("t1"),
            5,
            defaultChatProperties(),
            flakyThenSucceeds);

    List<ServerSentEvent<Object>> events =
        service
            .streamMessage(context(), chatRequest("hello"))
            .collectList()
            .block(Duration.ofSeconds(5));

    assertThat(attempts.get()).isEqualTo(3);
    assertThat(events).isNotNull().anySatisfy(e -> assertThat(e.event()).isEqualTo("done"));
  }

  @Test
  void neverRetries_oncePartialContentHasAlreadyStreamed() {
    AtomicInteger attempts = new AtomicInteger();
    MlAgentClient emitsThenFails =
        request -> {
          attempts.incrementAndGet();
          return Flux.concat(
              Mono.just(CHUNK), Flux.error(new MlAgentUnavailableException("dropped mid-stream")));
        };
    ChatOrchestrationService service =
        newService(
            CircuitBreaker.ofDefaults("t2"),
            Bulkhead.ofDefaults("t2"),
            5,
            defaultChatProperties(),
            emitsThenFails);

    List<ServerSentEvent<Object>> events =
        service
            .streamMessage(context(), chatRequest("hello"))
            .collectList()
            .block(Duration.ofSeconds(5));

    assertThat(attempts.get()).isEqualTo(1);
    assertThat(events)
        .isNotNull()
        .anySatisfy(
            e ->
                assertThat(e.data())
                    .isInstanceOfSatisfying(
                        ServiceErrorEvent.class,
                        err ->
                            assertThat(err.errorCode()).isEqualTo(ErrorCode.ML_AGENT_UNAVAILABLE)));
  }

  @Test
  void malformedResponseFailure_isNeverRetried() {
    AtomicInteger attempts = new AtomicInteger();
    MlAgentClient alwaysMalformed =
        request -> {
          attempts.incrementAndGet();
          return Flux.error(
              new com.pmbotservice.common.MlAgentMalformedResponseException("bad payload"));
        };
    ChatOrchestrationService service =
        newService(
            CircuitBreaker.ofDefaults("t3"),
            Bulkhead.ofDefaults("t3"),
            5,
            defaultChatProperties(),
            alwaysMalformed);

    service
        .streamMessage(context(), chatRequest("hello"))
        .collectList()
        .block(Duration.ofSeconds(5));

    assertThat(attempts.get()).isEqualTo(1);
  }

  @Test
  void disabledCircuitBreaker_isBypassed_soAnOpenBreakerNeverRejectsTheCall() {
    AtomicInteger callCount = new AtomicInteger();
    MlAgentClient succeeds =
        request ->
            Flux.defer(
                () -> {
                  callCount.incrementAndGet();
                  return Flux.just(DONE);
                });
    CircuitBreaker forcedOpen = CircuitBreaker.ofDefaults("cb-disabled");
    forcedOpen.transitionToForcedOpenState();
    ChatOrchestrationService service =
        newService(
            forcedOpen,
            Bulkhead.ofDefaults("bh-disabled"),
            1,
            defaultChatProperties(),
            succeeds,
            false);

    List<ServerSentEvent<Object>> events =
        service
            .streamMessage(context(), chatRequest("hello"))
            .collectList()
            .block(Duration.ofSeconds(5));

    assertThat(callCount.get()).isEqualTo(1);
    assertThat(events).extracting(ServerSentEvent::event).containsExactly("done");
    assertThat(forcedOpen.getMetrics().getNumberOfNotPermittedCalls()).isZero();
  }

  @Test
  void circuitBreakerOpens_afterRepeatedFailures_thenRejectsWithoutCallingTheAgent() {
    AtomicInteger callCount = new AtomicInteger();
    // Flux.defer so the counter only increments on an actual subscription — once
    // the breaker is open, CircuitBreakerOperator rejects before ever subscribing
    // to this stub's Flux, so the count correctly stops climbing.
    MlAgentClient alwaysFails =
        request ->
            Flux.defer(
                () -> {
                  callCount.incrementAndGet();
                  return Flux.error(new MlAgentCommunicationException("boom"));
                });
    CircuitBreaker circuitBreaker =
        CircuitBreaker.of(
            "cb-test",
            CircuitBreakerConfig.custom()
                .slidingWindowSize(2)
                .minimumNumberOfCalls(2)
                .failureRateThreshold(50)
                .waitDurationInOpenState(Duration.ofMinutes(1))
                .permittedNumberOfCallsInHalfOpenState(1)
                .build());
    Bulkhead bulkhead = Bulkhead.ofDefaults("bh-test");
    ChatOrchestrationService service =
        newService(circuitBreaker, bulkhead, 1, defaultChatProperties(), alwaysFails);

    for (int i = 0; i < 3; i++) {
      service
          .streamMessage(context(), chatRequest("hello"))
          .collectList()
          .block(Duration.ofSeconds(5));
    }
    assertThat(circuitBreaker.getState()).isEqualTo(CircuitBreaker.State.OPEN);

    int callsBeforeRejection = callCount.get();
    List<ServerSentEvent<Object>> events =
        service
            .streamMessage(context(), chatRequest("hello"))
            .collectList()
            .block(Duration.ofSeconds(5));

    assertThat(callCount.get())
        .isEqualTo(callsBeforeRejection); // the agent was never actually called again
    assertThat(events)
        .isNotNull()
        .anySatisfy(
            e ->
                assertThat(e.data())
                    .isInstanceOfSatisfying(
                        ServiceErrorEvent.class,
                        err ->
                            assertThat(err.errorCode())
                                .isEqualTo(ErrorCode.CONCURRENCY_LIMIT_REACHED)));
  }

  @Test
  void bulkheadRejects_whenMaxConcurrentCallsIsExceeded() {
    Bulkhead bulkhead =
        Bulkhead.of(
            "bh-full",
            BulkheadConfig.custom().maxConcurrentCalls(1).maxWaitDuration(Duration.ZERO).build());
    CircuitBreaker circuitBreaker = CircuitBreaker.ofDefaults("cb-passthrough");
    MlAgentClient holdsThePermitOpen = request -> Flux.concat(Mono.just(CHUNK), Mono.never());
    ChatOrchestrationService service =
        newService(circuitBreaker, bulkhead, 1, defaultChatProperties(), holdsThePermitOpen);

    Disposable firstCallHoldingThePermit =
        service.streamMessage(context(), chatRequest("hello")).subscribe();
    try {
      List<ServerSentEvent<Object>> events =
          service
              .streamMessage(context(), chatRequest("hello"))
              .collectList()
              .block(Duration.ofSeconds(5));

      assertThat(events)
          .isNotNull()
          .anySatisfy(
              e ->
                  assertThat(e.data())
                      .isInstanceOfSatisfying(
                          ServiceErrorEvent.class,
                          err ->
                              assertThat(err.errorCode())
                                  .isEqualTo(ErrorCode.CONCURRENCY_LIMIT_REACHED)));
    } finally {
      firstCallHoldingThePermit.dispose();
    }
  }

  @Test
  void totalDeadline_stopsAStreamThatNeverCompletesEvenWhileActivelyEmitting() {
    MlAgentClient infiniteChunks =
        request ->
            Flux.concat(Mono.just(CHUNK), Flux.interval(Duration.ofMillis(20)).map(i -> CHUNK));
    ChatProperties shortDeadline = new ChatProperties(4000, Duration.ofMillis(150));
    ChatOrchestrationService service =
        newService(
            CircuitBreaker.ofDefaults("t4"),
            Bulkhead.ofDefaults("t4"),
            1,
            shortDeadline,
            infiniteChunks);

    List<ServerSentEvent<Object>> events =
        service
            .streamMessage(context(), chatRequest("hello"))
            .collectList()
            .block(Duration.ofSeconds(3));

    assertThat(events).isNotNull().isNotEmpty();
    assertThat(events.getLast().data())
        .isInstanceOfSatisfying(
            ServiceErrorEvent.class,
            err -> assertThat(err.errorCode()).isEqualTo(ErrorCode.ML_AGENT_TIMEOUT));
  }

  @Test
  void messageOverConfiguredMaxLength_isRejectedWithoutCallingTheAgent() {
    AtomicInteger callCount = new AtomicInteger();
    MlAgentClient shouldNeverBeCalled =
        request -> {
          callCount.incrementAndGet();
          return Flux.just(DONE);
        };
    ChatProperties tinyLimit = new ChatProperties(5, Duration.ofSeconds(10));
    ChatOrchestrationService service =
        newService(
            CircuitBreaker.ofDefaults("t5"),
            Bulkhead.ofDefaults("t5"),
            1,
            tinyLimit,
            shouldNeverBeCalled);

    List<ServerSentEvent<Object>> events =
        service
            .streamMessage(context(), chatRequest("this message is too long"))
            .collectList()
            .block(Duration.ofSeconds(5));

    assertThat(callCount.get()).isZero();
    assertThat(events)
        .isNotNull()
        .anySatisfy(
            e ->
                assertThat(e.data())
                    .isInstanceOfSatisfying(
                        ServiceErrorEvent.class,
                        err -> assertThat(err.errorCode()).isEqualTo(ErrorCode.VALIDATION_ERROR)));
  }

  @Test
  void rejectedException_isNeverRetriedAndMapsToItsOwnErrorCode() {
    AtomicInteger attempts = new AtomicInteger();
    MlAgentClient alwaysRejected =
        request -> {
          attempts.incrementAndGet();
          return Flux.concat(
              Mono.just(CHUNK),
              Flux.error(
                  new MlAgentRejectedException(
                      ErrorCode.NOT_FOUND, "resource not found in that tenant")));
        };
    ChatOrchestrationService service =
        newService(
            CircuitBreaker.ofDefaults("t6"),
            Bulkhead.ofDefaults("t6"),
            5,
            defaultChatProperties(),
            alwaysRejected);

    List<ServerSentEvent<Object>> events =
        service
            .streamMessage(context(), chatRequest("hello"))
            .collectList()
            .block(Duration.ofSeconds(5));

    assertThat(attempts.get()).isEqualTo(1);
    assertThat(events)
        .isNotNull()
        .anySatisfy(
            e ->
                assertThat(e.data())
                    .isInstanceOfSatisfying(
                        ServiceErrorEvent.class,
                        err -> assertThat(err.errorCode()).isEqualTo(ErrorCode.NOT_FOUND)));
  }

  @Test
  void everyAgentEvent_isForwardedToTheFrontendAsIs_inOrder_withNoEventsAddedOrRemoved() {
    List<AnswerEvent> agentEvents =
        List.of(
            AnswerEvent.newBuilder()
                .setToolCall(
                    ToolCall.newBuilder()
                        .setToolCallId("t-1")
                        .setName("searchPolicies")
                        .setArgsJson("{\"status\":\"ACTIVE\"}"))
                .build(),
            AnswerEvent.newBuilder()
                .setToolResult(
                    ToolResult.newBuilder()
                        .setToolCallId("t-1")
                        .setStatus(ToolResult.Status.STATUS_OK)
                        .setMs(42)
                        .setRowCount(7))
                .build(),
            AnswerEvent.newBuilder().setChunk(Chunk.newBuilder().setDelta("Hello")).build(),
            AnswerEvent.newBuilder().setPing(Ping.newBuilder()).build(),
            AnswerEvent.newBuilder().setChunk(Chunk.newBuilder().setDelta(" world")).build(),
            AnswerEvent.newBuilder()
                .setPayload(
                    AnswerPayload.newBuilder()
                        .setPolicyManagerAnswerPayload(
                            PolicyManagerAnswerPayload.newBuilder()
                                .setRecommendation(
                                    PolicyManagerAnswerPayload.PolicyRecommendation.newBuilder()
                                        .setChangeType(
                                            PolicyManagerAnswerPayload.PolicyRecommendation
                                                .ChangeType.CHANGE_TYPE_NO_CHANGE)
                                        .setRationale("r"))))
                .build(),
            AnswerEvent.newBuilder()
                .setDone(
                    Done.newBuilder()
                        .setStopReason(Done.StopReason.STOP_REASON_TRUNCATED)
                        .setLatencyMs(1800)
                        .setTokensIn(12)
                        .setTokensOut(140))
                .build());
    ChatOrchestrationService service =
        newService(
            CircuitBreaker.ofDefaults("t10"),
            Bulkhead.ofDefaults("t10"),
            5,
            defaultChatProperties(),
            request -> Flux.fromIterable(agentEvents));

    List<ServerSentEvent<Object>> events =
        service
            .streamMessage(context(), chatRequest("hello"))
            .collectList()
            .block(Duration.ofSeconds(5));

    assertThat(events).isNotNull().hasSize(agentEvents.size());
    for (int i = 0; i < agentEvents.size(); i++) {
      AnswerEvent sent = agentEvents.get(i);
      ServerSentEvent<Object> received = events.get(i);
      assertThat(received.id()).isEqualTo(String.valueOf(i));
      assertThat(received.event()).isEqualTo(SseEvents.eventName(sent));
      assertThat(received.data()).isEqualTo(SseEvents.toJson(sent));
    }
    assertThat(events)
        .extracting(ServerSentEvent::event)
        .containsExactly("tool_call", "tool_result", "chunk", "ping", "chunk", "payload", "done");
  }

  @Test
  void agentErrorEvent_isForwardedAsIs_notRetried_andNotConvertedIntoAServiceError() {
    AtomicInteger attempts = new AtomicInteger();
    AnswerEvent agentError =
        AnswerEvent.newBuilder()
            .setError(
                Error.newBuilder()
                    .setCode(Error.Code.ERROR_CODE_DATA_UNAVAILABLE)
                    .setRetryable(true))
            .build();
    MlAgentClient emitsAgentError =
        request ->
            Flux.defer(
                () -> {
                  attempts.incrementAndGet();
                  return Flux.just(agentError);
                });
    ChatOrchestrationService service =
        newService(
            CircuitBreaker.ofDefaults("t11"),
            Bulkhead.ofDefaults("t11"),
            5,
            defaultChatProperties(),
            emitsAgentError);

    List<ServerSentEvent<Object>> events =
        service
            .streamMessage(context(), chatRequest("hello"))
            .collectList()
            .block(Duration.ofSeconds(5));

    assertThat(attempts.get()).isEqualTo(1);
    assertThat(events).isNotNull().hasSize(1);
    assertThat(events.getFirst().event()).isEqualTo("error");
    assertThat(events.getFirst().data())
        .isEqualTo("{\"error\":{\"code\":\"ERROR_CODE_DATA_UNAVAILABLE\",\"retryable\":true}}");
  }

  @Test
  void backendFailure_isTheOnlyFailureThatProducesAServiceErrorEvent() {
    MlAgentClient unreachable =
        request -> Flux.error(new MlAgentUnavailableException("connection refused"));
    ChatOrchestrationService service =
        newService(
            CircuitBreaker.ofDefaults("t12"),
            Bulkhead.ofDefaults("t12"),
            0,
            defaultChatProperties(),
            unreachable);

    List<ServerSentEvent<Object>> events =
        service
            .streamMessage(context(), chatRequest("hello"))
            .collectList()
            .block(Duration.ofSeconds(5));

    assertThat(events).isNotNull().hasSize(1);
    assertThat(events.getFirst().event()).isEqualTo("service_error");
    assertThat(events.getFirst().data())
        .isInstanceOfSatisfying(
            ServiceErrorEvent.class,
            err -> assertThat(err.errorCode()).isEqualTo(ErrorCode.ML_AGENT_UNAVAILABLE));
  }

  @Test
  void history_isForwardedToTheMlAgentRequestUntouched() {
    AtomicReference<MlAgentRequest> captured = new AtomicReference<>();
    MlAgentClient capturing =
        request -> {
          captured.set(request);
          return Flux.just(DONE);
        };
    ChatOrchestrationService service =
        newService(
            CircuitBreaker.ofDefaults("t8"),
            Bulkhead.ofDefaults("t8"),
            5,
            defaultChatProperties(),
            capturing);
    ChatRequest request =
        new ChatRequest(
            List.of(new HistoryTurn("user", "hi"), new HistoryTurn("assistant", "hello")),
            "req-1",
            null,
            null,
            null,
            "hello");

    service.streamMessage(context(), request).collectList().block(Duration.ofSeconds(5));

    assertThat(captured.get()).isNotNull();
    assertThat(captured.get().history())
        .containsExactly(
            new MlAgentRequest.HistoryTurn("user", "hi"),
            new MlAgentRequest.HistoryTurn("assistant", "hello"));
  }

  private MlAgentRequest captureMlRequest(RequestContext context, ChatRequest request) {
    AtomicReference<MlAgentRequest> captured = new AtomicReference<>();
    MlAgentClient capturing =
        mlRequest -> {
          captured.set(mlRequest);
          return Flux.just(DONE);
        };
    ChatOrchestrationService service =
        newService(
            CircuitBreaker.ofDefaults("t-capture"),
            Bulkhead.ofDefaults("t-capture"),
            5,
            defaultChatProperties(),
            capturing);
    service.streamMessage(context, request).collectList().block(Duration.ofSeconds(5));
    return captured.get();
  }

  @Test
  void operatorId_isForwardedFromTheRequestBody_neverFromContextUserId() {
    // context() carries userId "analyst-1"; the body's operatorId is what reaches the agent.
    MlAgentRequest sent =
        captureMlRequest(context(), new ChatRequest(null, "req-1", "op-7", null, null, "hello"));

    assertThat(sent.operatorId()).isEqualTo("op-7");
  }

  @Test
  void absentOperatorId_staysNull_neverDefaultedFromTheContext() {
    MlAgentRequest sent = captureMlRequest(context(), chatRequest("hello"));

    assertThat(sent.operatorId()).isNull();
  }

  @Test
  void policyContextAndEffort_areForwardedAsIs() {
    ChatRequest request =
        new ChatRequest(
            null, "req-1", null, new PolicyContext("baseline-01"), Effort.EFFORT_MEDIUM, "hello");

    MlAgentRequest sent = captureMlRequest(context(), request);

    assertThat(sent.policyContext()).isEqualTo(new MlAgentRequest.PolicyContext("baseline-01"));
    assertThat(sent.effort()).isEqualTo("EFFORT_MEDIUM");
  }

  @Test
  void absentEffort_staysNull() {
    MlAgentRequest sent = captureMlRequest(context(), chatRequest("hello"));

    assertThat(sent.effort()).isNull();
  }

  @Test
  void absentPolicyContext_staysNull() {
    MlAgentRequest sent = captureMlRequest(context(), chatRequest("hello"));

    assertThat(sent.policyContext()).isNull();
  }

  @Test
  void accessToken_isPassedFromRequestContextToTheMlAgentRequest() {
    AtomicReference<MlAgentRequest> captured = new AtomicReference<>();
    MlAgentClient capturing =
        request -> {
          captured.set(request);
          return Flux.just(DONE);
        };
    ChatOrchestrationService service =
        newService(
            CircuitBreaker.ofDefaults("t-token"),
            Bulkhead.ofDefaults("t-token"),
            5,
            defaultChatProperties(),
            capturing);
    RequestContext authenticated =
        new RequestContext("tenant-1", "org-1", "analyst-1", "corr-1", "token-1");

    service
        .streamMessage(authenticated, chatRequest("hello"))
        .collectList()
        .block(Duration.ofSeconds(5));

    assertThat(captured.get().accessToken()).isEqualTo("token-1");
  }

  @Test
  void missingHistory_isMappedToAnEmptyList_neverNull() {
    AtomicReference<MlAgentRequest> captured = new AtomicReference<>();
    MlAgentClient capturing =
        request -> {
          captured.set(request);
          return Flux.just(DONE);
        };
    ChatOrchestrationService service =
        newService(
            CircuitBreaker.ofDefaults("t9"),
            Bulkhead.ofDefaults("t9"),
            5,
            defaultChatProperties(),
            capturing);

    service
        .streamMessage(context(), chatRequest("hello"))
        .collectList()
        .block(Duration.ofSeconds(5));

    assertThat(captured.get().history()).isEmpty();
  }
}
