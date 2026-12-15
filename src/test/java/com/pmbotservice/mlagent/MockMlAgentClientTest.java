package com.pmbotservice.mlagent;

import static org.assertj.core.api.Assertions.assertThat;

import com.cmbotservice.mlagent.grpc.v1.AnswerEvent;
import com.cmbotservice.mlagent.grpc.v1.AnswerEvent.EventCase;
import com.cmbotservice.mlagent.grpc.v1.Condition;
import com.cmbotservice.mlagent.grpc.v1.ConditionGroup;
import com.cmbotservice.mlagent.grpc.v1.Error;
import com.cmbotservice.mlagent.grpc.v1.PolicyManagerAnswerPayload;
import com.cmbotservice.mlagent.grpc.v1.PolicyManagerAnswerPayload.PolicyRecommendation;
import com.cmbotservice.mlagent.grpc.v1.PolicyManagerAnswerPayload.PolicyRecommendation.ChangeType;
import com.cmbotservice.mlagent.grpc.v1.ProposedPolicy;
import com.cmbotservice.mlagent.grpc.v1.ToolResult;
import com.pmbotservice.common.MlAgentCommunicationException;
import com.pmbotservice.common.MlAgentRejectedException;
import java.time.Duration;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import reactor.test.StepVerifier;

class MockMlAgentClientTest {

  private final MockMlAgentClient client = new MockMlAgentClient(5L, 5L);

  private static MlAgentRequest request(String message) {
    return request(message, null);
  }

  private static MlAgentRequest request(String message, MlAgentRequest.PolicyContext context) {
    return new MlAgentRequest(
        "tenant-1",
        "org-1",
        List.of(),
        "msg-1",
        "analyst-1",
        "corr-1",
        "req-1",
        message,
        context,
        null,
        null);
  }

  private List<AnswerEvent> events(MlAgentRequest request) {
    return client.streamResponse(request).collectList().block(Duration.ofSeconds(2));
  }

  private PolicyManagerAnswerPayload payloadOf(MlAgentRequest request) {
    return events(request).stream()
        .filter(e -> e.getEventCase() == EventCase.PAYLOAD)
        .findFirst()
        .orElseThrow()
        .getPayload()
        .getPolicyManagerAnswerPayload();
  }

  @Test
  void successScenario_emitsToolTraceThenAnInlineComponentBetweenChunksThenPayloadThenDone() {
    StepVerifier.create(client.streamResponse(request("Recommend a policy for missed fraud")))
        .assertNext(
            e -> {
              assertThat(e.getEventCase()).isEqualTo(EventCase.TOOL_CALL);
              assertThat(e.getToolCall().getName()).isEqualTo("getPolicySet");
            })
        .assertNext(
            e -> {
              assertThat(e.getEventCase()).isEqualTo(EventCase.TOOL_RESULT);
              assertThat(e.getToolResult().getStatus()).isEqualTo(ToolResult.Status.STATUS_OK);
            })
        .assertNext(e -> assertThat(e.getEventCase()).isEqualTo(EventCase.CHUNK))
        .assertNext(e -> assertThat(e.getEventCase()).isEqualTo(EventCase.COMPONENT))
        .assertNext(e -> assertThat(e.getEventCase()).isEqualTo(EventCase.CHUNK))
        .thenConsumeWhile(e -> e.getEventCase() == EventCase.CHUNK)
        .assertNext(e -> assertThat(e.getEventCase()).isEqualTo(EventCase.PAYLOAD))
        .assertNext(e -> assertThat(e.getEventCase()).isEqualTo(EventCase.DONE))
        .verifyComplete();
  }

  @ParameterizedTest
  @ValueSource(strings = {"hello", "trigger:no-change", "trigger:slow"})
  void recommendationTurns_emitTheCompletePayloadRecommendationAsAnInlineComponent(String prompt) {
    List<AnswerEvent> events = events(request(prompt));
    AnswerEvent component =
        events.stream().filter(AnswerEvent::hasComponent).findFirst().orElseThrow();
    AnswerEvent payload = events.stream().filter(AnswerEvent::hasPayload).findFirst().orElseThrow();
    int position = events.indexOf(component);

    assertThat(events).filteredOn(AnswerEvent::hasComponent).hasSize(1);
    assertThat(component.getComponent().getPolicyRecommendation())
        .isEqualTo(payload.getPayload().getPolicyManagerAnswerPayload().getRecommendation());
    assertThat(events.get(position - 1).hasChunk()).isTrue();
    assertThat(events.get(position + 1).hasChunk()).isTrue();
  }

  @Test
  void successScenario_toolCallAndResultShareTheSameToolCallId() {
    List<AnswerEvent> events = events(request("hello"));

    assertThat(events.get(0).getToolCall().getToolCallId())
        .isEqualTo(events.get(1).getToolResult().getToolCallId());
  }

  @Test
  void toolCall_echoesThePolicySetIdFromTheRequest_orFallsBackToAFixture() {
    assertThat(
            events(request("hello", new MlAgentRequest.PolicyContext("baseline-09")))
                .getFirst()
                .getToolCall()
                .getArgsJson())
        .isEqualTo("{\"policySetId\":\"baseline-09\"}");
    assertThat(events(request("hello")).getFirst().getToolCall().getArgsJson())
        .isEqualTo("{\"policySetId\":\"mock-policy-set-01\"}");
  }

  @Test
  void newRecommendation_carriesTitleProseRationaleAndAStructuredPolicy_butNoSimulation() {
    PolicyManagerAnswerPayload payload = payloadOf(request("hello"));

    PolicyRecommendation recommendation = payload.getRecommendation();
    assertThat(recommendation.getChangeType()).isEqualTo(ChangeType.CHANGE_TYPE_NEW);
    assertThat(recommendation.getTitle()).isNotBlank();
    assertThat(recommendation.getDescription()).isNotBlank();
    assertThat(recommendation.getRationale()).isNotBlank();
    assertThat(recommendation.hasPolicy()).isTrue();
    assertThat(payload.hasSimulation())
        .as("the contract says simulation is never set yet")
        .isFalse();
  }

  @Test
  void proposedPolicy_followsTheContractsStructureRules_andExercisesEveryOperandKind() {
    ProposedPolicy policy = payloadOf(request("hello")).getRecommendation().getPolicy();

    assertThat(policy.getChannelsList()).isNotEmpty();
    assertThat(policy.getEventTypesList()).isNotEmpty();
    assertThat(policy.getConditionGroupsList()).isNotEmpty();
    assertThat(policy.getConditionGroupsList())
        .allSatisfy(
            group -> {
              // "JOIN_UNSPECIFIED: never sent by this service"; every group has a condition.
              assertThat(group.getJoin()).isNotEqualTo(ConditionGroup.Join.JOIN_UNSPECIFIED);
              assertThat(group.getConditionsList()).isNotEmpty();
            });
    assertThat(policy.getConditionGroupsList())
        .extracting(ConditionGroup::getJoin)
        .contains(ConditionGroup.Join.JOIN_ALL, ConditionGroup.Join.JOIN_ANY);
    List<Condition> conditions =
        policy.getConditionGroupsList().stream()
            .flatMap(group -> group.getConditionsList().stream())
            .toList();
    assertThat(conditions)
        .allSatisfy(
            c -> {
              assertThat(c.getFact()).isNotBlank();
              assertThat(c.getFactDisplayName()).isEqualTo(c.getFact());
              assertThat(c.getOperator()).isNotBlank();
              assertThat(c.getOperatorDisplayName()).isNotBlank();
              assertThat(c.getOperandCase()).isNotEqualTo(Condition.OperandCase.OPERAND_NOT_SET);
            });
    assertThat(conditions)
        .extracting(Condition::getOperandCase)
        .containsExactlyInAnyOrder(
            Condition.OperandCase.VALUE,
            Condition.OperandCase.RANGE,
            Condition.OperandCase.LIST_NAME,
            Condition.OperandCase.OTHER_FACT,
            Condition.OperandCase.IS_EMPTY);
    assertThat(policy.getAction().getType()).isEqualTo("REVIEW");
    assertThat(policy.getAction().getDisplayName()).isEqualTo("Review");
  }

  @Test
  void noChangeTrigger_sendsANoChangeRecommendation_withRationaleOnly() {
    assertThat(events(request("trigger:no-change")))
        .extracting(AnswerEvent::getEventCase)
        .containsOnlyOnce(EventCase.PAYLOAD)
        .endsWith(EventCase.DONE);
    PolicyRecommendation recommendation =
        payloadOf(request("trigger:no-change")).getRecommendation();
    assertThat(recommendation.getChangeType()).isEqualTo(ChangeType.CHANGE_TYPE_NO_CHANGE);
    assertThat(recommendation.getRationale()).isNotBlank();
    assertThat(recommendation.getTitle()).isEmpty();
    assertThat(recommendation.getDescription()).isEmpty();
    assertThat(recommendation.hasPolicy()).isFalse();
  }

  @ParameterizedTest
  @ValueSource(strings = {"trigger:needs-input", "trigger:answer"})
  void turnsWithoutARecommendation_sendTextButNoPayload(String trigger) {
    List<AnswerEvent> events = events(request(trigger));

    assertThat(events)
        .extracting(AnswerEvent::getEventCase)
        .doesNotContain(EventCase.PAYLOAD, EventCase.COMPONENT);
    assertThat(events).extracting(AnswerEvent::getEventCase).contains(EventCase.CHUNK);
    assertThat(events.getLast().getEventCase()).isEqualTo(EventCase.DONE);
  }

  @Test
  void errorScenario_failsTheFluxWithACommunicationException() {
    StepVerifier.create(client.streamResponse(request("trigger:error please")))
        .expectError(MlAgentCommunicationException.class)
        .verify(Duration.ofSeconds(2));
  }

  @Test
  void rejectedScenario_failsTheFluxWithMlAgentRejectedException() {
    StepVerifier.create(client.streamResponse(request("trigger:rejected")))
        .expectError(MlAgentRejectedException.class)
        .verify(Duration.ofSeconds(2));
  }

  @Test
  void agentErrorScenario_emitsTheAgentsOwnErrorEvent_ratherThanFailingTheFlux() {
    StepVerifier.create(client.streamResponse(request("trigger:agent-error")))
        .assertNext(
            e -> {
              assertThat(e.getEventCase()).isEqualTo(EventCase.ERROR);
              assertThat(e.getError().getCode()).isEqualTo(Error.Code.ERROR_CODE_DATA_UNAVAILABLE);
              assertThat(e.getError().getRetryable()).isTrue();
            })
        .verifyComplete();
  }

  @Test
  void emptyScenario_emitsOnlyDone() {
    StepVerifier.create(client.streamResponse(request("trigger:empty")))
        .assertNext(e -> assertThat(e.getEventCase()).isEqualTo(EventCase.DONE))
        .verifyComplete();
  }

  @Test
  void timeoutScenario_neverEmitsAnything() {
    // The mock has no timeout logic of its own (ChatOrchestrationService's .timeout()
    // operator is what ends this in production) — this just proves it hangs cleanly.
    StepVerifier.create(client.streamResponse(request("trigger:timeout")))
        .expectSubscription()
        .expectNoEvent(Duration.ofMillis(50))
        .thenCancel()
        .verify(Duration.ofSeconds(2));
  }

  @Test
  void slowScenario_usesTheConfiguredSlowerDelayBetweenChunks() {
    long slowDelayMs = 10_000L;
    MockMlAgentClient slowClient = new MockMlAgentClient(5L, slowDelayMs);

    StepVerifier.withVirtualTime(() -> slowClient.streamResponse(request("trigger:slow")))
        .expectNextCount(2) // tool_call, tool_result arrive immediately
        .expectNoEvent(Duration.ofMillis(slowDelayMs - 100))
        .thenAwait(Duration.ofMillis(200))
        .assertNext(e -> assertThat(e.getEventCase()).isEqualTo(EventCase.CHUNK))
        .thenCancel()
        .verify(Duration.ofSeconds(2));
  }
}
