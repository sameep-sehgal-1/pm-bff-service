package com.pmbotservice.sse;

import static org.assertj.core.api.Assertions.assertThat;

import com.cmbotservice.mlagent.grpc.v1.AnswerComponent;
import com.cmbotservice.mlagent.grpc.v1.AnswerEvent;
import com.cmbotservice.mlagent.grpc.v1.AnswerPayload;
import com.cmbotservice.mlagent.grpc.v1.Chunk;
import com.cmbotservice.mlagent.grpc.v1.Condition;
import com.cmbotservice.mlagent.grpc.v1.ConditionGroup;
import com.cmbotservice.mlagent.grpc.v1.Done;
import com.cmbotservice.mlagent.grpc.v1.Error;
import com.cmbotservice.mlagent.grpc.v1.Ping;
import com.cmbotservice.mlagent.grpc.v1.PolicyAction;
import com.cmbotservice.mlagent.grpc.v1.PolicyManagerAnswerPayload;
import com.cmbotservice.mlagent.grpc.v1.PolicyManagerAnswerPayload.PolicyRecommendation;
import com.cmbotservice.mlagent.grpc.v1.ProposedPolicy;
import com.cmbotservice.mlagent.grpc.v1.ToolCall;
import com.cmbotservice.mlagent.grpc.v1.ToolResult;
import com.cmbotservice.mlagent.grpc.v1.ValueRange;
import com.google.protobuf.util.JsonFormat;
import com.pmbotservice.common.ErrorCode;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.http.codec.ServerSentEvent;

/**
 * Pins the frontend-facing wire format: each ML Agent {@link AnswerEvent} becomes one SSE event
 * whose name is the agent's own oneof field name and whose data is the agent's own message in
 * canonical proto3 JSON — no renamed fields, no renamed events, no reshaping, nothing dropped.
 */
class SseEventsTest {

  private static final AnswerEvent CHUNK =
      AnswerEvent.newBuilder().setChunk(Chunk.newBuilder().setDelta("Hello")).build();

  private static final AnswerEvent TOOL_CALL =
      AnswerEvent.newBuilder()
          .setToolCall(
              ToolCall.newBuilder()
                  .setToolCallId("t-1")
                  .setName("searchPolicies")
                  .setArgsJson("{\"status\":\"ACTIVE\"}"))
          .build();

  private static final AnswerEvent TOOL_RESULT =
      AnswerEvent.newBuilder()
          .setToolResult(
              ToolResult.newBuilder()
                  .setToolCallId("t-1")
                  .setStatus(ToolResult.Status.STATUS_OK)
                  .setMs(42)
                  .setRowCount(7))
          .build();

  /** A NEW recommendation whose one condition's operand is the default-valued is_empty=false. */
  private static final AnswerEvent PAYLOAD =
      AnswerEvent.newBuilder()
          .setPayload(
              AnswerPayload.newBuilder()
                  .setPolicyManagerAnswerPayload(
                      PolicyManagerAnswerPayload.newBuilder()
                          .setRecommendation(
                              PolicyRecommendation.newBuilder()
                                  .setChangeType(PolicyRecommendation.ChangeType.CHANGE_TYPE_NEW)
                                  .setTitle("t")
                                  .setRationale("r")
                                  .setPolicy(
                                      ProposedPolicy.newBuilder()
                                          .addChannels("MOBILE")
                                          .addConditionGroups(
                                              ConditionGroup.newBuilder()
                                                  .setJoin(ConditionGroup.Join.JOIN_ANY)
                                                  .addConditions(
                                                      Condition.newBuilder()
                                                          .setFact("device.fingerprint")
                                                          .setFactDisplayName("device.fingerprint")
                                                          .setOperator("EMPTY")
                                                          .setOperatorDisplayName("Not Empty")
                                                          .setIsEmpty(false))
                                                  .addConditions(
                                                      Condition.newBuilder()
                                                          .setFact("transaction.amount")
                                                          .setOperator("BETWEEN")
                                                          .setRange(
                                                              ValueRange.newBuilder()
                                                                  .setLower("1")
                                                                  .setUpper("2"))))
                                          .setAction(
                                              PolicyAction.newBuilder()
                                                  .setType("REVIEW")
                                                  .setDisplayName("Review"))))))
          .build();

  /** A NO_CHANGE recommendation: no policy, and no simulation. */
  private static final AnswerEvent NO_CHANGE_PAYLOAD =
      AnswerEvent.newBuilder()
          .setPayload(
              AnswerPayload.newBuilder()
                  .setPolicyManagerAnswerPayload(
                      PolicyManagerAnswerPayload.newBuilder()
                          .setRecommendation(
                              PolicyRecommendation.newBuilder()
                                  .setChangeType(
                                      PolicyRecommendation.ChangeType.CHANGE_TYPE_NO_CHANGE)
                                  .setRationale("r"))))
          .build();

  private static final AnswerEvent DONE =
      AnswerEvent.newBuilder()
          .setDone(
              Done.newBuilder()
                  .setStopReason(Done.StopReason.STOP_REASON_COMPLETED)
                  .setLatencyMs(1800)
                  .setTokensIn(12)
                  .setTokensOut(140))
          .build();

  private static final AnswerEvent ERROR =
      AnswerEvent.newBuilder()
          .setError(
              Error.newBuilder().setCode(Error.Code.ERROR_CODE_MODEL_REFUSED).setRetryable(false))
          .build();

  private static final AnswerEvent PING =
      AnswerEvent.newBuilder().setPing(Ping.newBuilder()).build();

  private static final AnswerEvent COMPONENT =
      AnswerEvent.newBuilder()
          .setComponent(
              AnswerComponent.newBuilder()
                  .setPolicyRecommendation(
                      PAYLOAD.getPayload().getPolicyManagerAnswerPayload().getRecommendation()))
          .build();

  @Test
  void eventName_isTheAgentsOwnOneofFieldName_forEveryEventType() {
    assertThat(SseEvents.fromAnswerEvent(CHUNK).event()).isEqualTo("chunk");
    assertThat(SseEvents.fromAnswerEvent(TOOL_CALL).event()).isEqualTo("tool_call");
    assertThat(SseEvents.fromAnswerEvent(TOOL_RESULT).event()).isEqualTo("tool_result");
    assertThat(SseEvents.fromAnswerEvent(PAYLOAD).event()).isEqualTo("payload");
    assertThat(SseEvents.fromAnswerEvent(DONE).event()).isEqualTo("done");
    assertThat(SseEvents.fromAnswerEvent(ERROR).event()).isEqualTo("error");
    assertThat(SseEvents.fromAnswerEvent(PING).event()).isEqualTo("ping");
    assertThat(SseEvents.fromAnswerEvent(COMPONENT).event()).isEqualTo("component");
  }

  @Test
  void everyOneofArmOfTheContract_hasANameDerivedFromTheDescriptor() {
    // Guards against a new arm being added to chat_agent.proto without flowing through:
    // every oneof field is exercised by name, none via a hand-written mapping.
    List<String> contractArms =
        AnswerEvent.getDescriptor().getOneofs().getFirst().getFields().stream()
            .map(f -> f.getName())
            .toList();
    assertThat(contractArms)
        .containsExactly(
            "chunk", "tool_call", "tool_result", "payload", "done", "error", "ping", "component");
  }

  @Test
  void data_keepsTheAgentsFieldNamesNestingAndEnumNames_untranslated() {
    assertThat(data(CHUNK)).isEqualTo("{\"chunk\":{\"delta\":\"Hello\"}}");
    assertThat(data(TOOL_CALL))
        .isEqualTo(
            "{\"tool_call\":{\"tool_call_id\":\"t-1\",\"name\":\"searchPolicies\","
                + "\"args_json\":\"{\\\"status\\\":\\\"ACTIVE\\\"}\"}}");
    assertThat(data(TOOL_RESULT))
        .isEqualTo(
            "{\"tool_result\":{\"tool_call_id\":\"t-1\",\"status\":\"STATUS_OK\","
                + "\"ms\":\"42\",\"row_count\":\"7\"}}");
    assertThat(data(PAYLOAD))
        .isEqualTo(
            "{\"payload\":{\"policy_manager_answer_payload\":{"
                + "\"recommendation\":{\"change_type\":\"CHANGE_TYPE_NEW\",\"title\":\"t\","
                + "\"description\":\"\",\"rationale\":\"r\",\"policy\":{"
                + "\"channels\":[\"MOBILE\"],\"event_types\":[],\"condition_groups\":[{"
                + "\"join\":\"JOIN_ANY\",\"conditions\":["
                // The oneof operand is printed even at its default value (is_empty: false).
                + "{\"fact\":\"device.fingerprint\",\"fact_display_name\":\"device.fingerprint\","
                + "\"operator\":\"EMPTY\",\"operator_display_name\":\"Not Empty\","
                + "\"is_empty\":false},"
                + "{\"fact\":\"transaction.amount\",\"fact_display_name\":\"\","
                + "\"operator\":\"BETWEEN\",\"operator_display_name\":\"\","
                + "\"range\":{\"lower\":\"1\",\"upper\":\"2\"}}]}],"
                + "\"action\":{\"type\":\"REVIEW\",\"display_name\":\"Review\"}}}}}}");
    assertThat(data(DONE))
        .isEqualTo(
            "{\"done\":{\"stop_reason\":\"STOP_REASON_COMPLETED\",\"latency_ms\":\"1800\","
                + "\"tokens_in\":\"12\",\"tokens_out\":\"140\"}}");
    assertThat(data(ERROR))
        .isEqualTo("{\"error\":{\"code\":\"ERROR_CODE_MODEL_REFUSED\",\"retryable\":false}}");
    assertThat(data(PING)).isEqualTo("{\"ping\":{}}");
  }

  @Test
  void payload_absentMessages_areOmitted_neverSentEmpty() {
    assertThat(data(NO_CHANGE_PAYLOAD))
        .isEqualTo(
            "{\"payload\":{\"policy_manager_answer_payload\":{\"recommendation\":{"
                + "\"change_type\":\"CHANGE_TYPE_NO_CHANGE\",\"title\":\"\",\"description\":\"\","
                + "\"rationale\":\"r\"}}}}");
  }

  @Test
  void component_reusesTheCompleteRecommendation_withoutThePayloadWrapper() {
    AnswerEvent noChangeComponent =
        AnswerEvent.newBuilder()
            .setComponent(
                AnswerComponent.newBuilder()
                    .setPolicyRecommendation(
                        NO_CHANGE_PAYLOAD
                            .getPayload()
                            .getPolicyManagerAnswerPayload()
                            .getRecommendation()))
            .build();
    assertThat(data(noChangeComponent))
        .isEqualTo(
            "{\"component\":{\"policy_recommendation\":{"
                + "\"change_type\":\"CHANGE_TYPE_NO_CHANGE\",\"title\":\"\",\"description\":\"\","
                + "\"rationale\":\"r\"}}}");
    assertThat(data(COMPONENT))
        .startsWith(
            "{\"component\":{\"policy_recommendation\":{\"change_type\":\"CHANGE_TYPE_NEW\"")
        .contains("\"policy\":{", "\"is_empty\":false")
        .doesNotContain("\"payload\"", "\"recommendation\"");
  }

  @Test
  void payloadArm_usesFieldNumber2_leaving1ForTheSharedContractsCaseManagerArm() {
    // The Policy Manager arm takes a new number; 1 stays the shared contract's Case Manager arm.
    assertThat(
            AnswerPayload.getDescriptor()
                .findFieldByName("policy_manager_answer_payload")
                .getNumber())
        .isEqualTo(2);
    assertThat(AnswerPayload.getDescriptor().findFieldByNumber(1)).isNull();
  }

  @Test
  void data_neverDropsFieldsThatHoldTheirDefaultValue() {
    AnswerEvent allDefaults =
        AnswerEvent.newBuilder()
            .setToolResult(ToolResult.newBuilder()) // status UNSPECIFIED, ms 0, no row_count
            .build();

    assertThat(data(allDefaults))
        .isEqualTo(
            "{\"tool_result\":{\"tool_call_id\":\"\",\"status\":\"STATUS_UNSPECIFIED\",\"ms\":\"0\"}}");
  }

  @Test
  void data_roundTripsBackToTheIdenticalProtoMessage_forEveryEventType() throws Exception {
    for (AnswerEvent original :
        List.of(
            CHUNK,
            TOOL_CALL,
            TOOL_RESULT,
            PAYLOAD,
            NO_CHANGE_PAYLOAD,
            DONE,
            ERROR,
            PING,
            COMPONENT)) {
      AnswerEvent.Builder parsed = AnswerEvent.newBuilder();
      JsonFormat.parser().merge(data(original), parsed);
      assertThat(parsed.build())
          .as("round trip of %s", original.getEventCase())
          .isEqualTo(original);
    }
  }

  @Test
  void serviceError_isTheOnlyBackendDefinedEvent_andUsesItsOwnDistinctName() {
    ServiceErrorEvent error =
        new ServiceErrorEvent("m-1", ErrorCode.ML_AGENT_TIMEOUT, "timed out", Instant.EPOCH);

    ServerSentEvent<Object> sse = SseEvents.fromServiceError(error);

    assertThat(sse.event()).isEqualTo("service_error").isNotEqualTo("error");
    assertThat(sse.data()).isEqualTo(error);
  }

  @Test
  void withId_addsOnlyTheTransportFrameId_leavingNameAndDataUntouched() {
    ServerSentEvent<Object> original = SseEvents.fromAnswerEvent(TOOL_CALL);

    ServerSentEvent<Object> numbered = SseEvents.withId(3, original);

    assertThat(numbered.id()).isEqualTo("3");
    assertThat(numbered.event()).isEqualTo(original.event());
    assertThat(numbered.data()).isEqualTo(original.data());
  }

  private static String data(AnswerEvent event) {
    Object data = SseEvents.fromAnswerEvent(event).data();
    assertThat(data).isInstanceOf(String.class);
    return (String) data;
  }
}
