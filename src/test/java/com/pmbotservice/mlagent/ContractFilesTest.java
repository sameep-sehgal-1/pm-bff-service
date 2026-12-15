package com.pmbotservice.mlagent;

import static org.assertj.core.api.Assertions.assertThat;

import com.cmbotservice.mlagent.grpc.v1.AnswerComponent;
import com.cmbotservice.mlagent.grpc.v1.AnswerEvent;
import com.cmbotservice.mlagent.grpc.v1.AskPolicyManagerRequest;
import com.cmbotservice.mlagent.grpc.v1.ChatAgentGrpc;
import com.pmbotservice.web.dto.Effort;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * Guards the Thoughtful Labs contract: common.proto and policy_manager.proto are compiled exactly
 * as delivered in {@code docs/}, our chat_agent.proto differs from theirs only by the Case Manager
 * parts, and the wire facts that follow from them do not drift.
 */
class ContractFilesTest {

  @ParameterizedTest
  @ValueSource(strings = {"orchestrator/v1/common.proto", "orchestrator/v1/policy_manager.proto"})
  void compiledProto_isByteIdenticalToTheDeliveredContract(String file) throws IOException {
    assertThat(Files.readAllBytes(Path.of("src/main/proto", file)))
        .isEqualTo(Files.readAllBytes(Path.of("docs", file)));
  }

  @Test
  void rpcPath_usesTheContractsPackage() {
    assertThat(ChatAgentGrpc.getAskPolicyManagerMethod().getFullMethodName())
        .isEqualTo("cmbotservice.mlagent.v1.ChatAgent/AskPolicyManager");
  }

  @Test
  void requestFieldNumbers_matchTheContract() {
    assertThat(AskPolicyManagerRequest.REQUEST_CONTEXT_FIELD_NUMBER).isEqualTo(1);
    assertThat(AskPolicyManagerRequest.OPERATOR_ID_FIELD_NUMBER).isEqualTo(2);
    assertThat(AskPolicyManagerRequest.PROMPT_FIELD_NUMBER).isEqualTo(3);
    assertThat(AskPolicyManagerRequest.POLICY_CONTEXT_FIELD_NUMBER).isEqualTo(4);
    assertThat(AskPolicyManagerRequest.HISTORY_FIELD_NUMBER).isEqualTo(5);
    assertThat(AskPolicyManagerRequest.EFFORT_FIELD_NUMBER).isEqualTo(6);
    assertThat(AskPolicyManagerRequest.PolicyContext.POLICY_SET_ID_FIELD_NUMBER).isEqualTo(1);
  }

  @Test
  void componentFieldNumbersAndRecommendationType_matchTheContract() {
    assertThat(AnswerEvent.COMPONENT_FIELD_NUMBER).isEqualTo(8);
    assertThat(AnswerComponent.POLICY_RECOMMENDATION_FIELD_NUMBER).isEqualTo(1);
    assertThat(AnswerComponent.getDescriptor().findFieldByNumber(1).getMessageType().getFullName())
        .isEqualTo("cmbotservice.mlagent.v1.PolicyManagerAnswerPayload.PolicyRecommendation");
  }

  @Test
  void restEffortValues_areExactlyTheContractsEffortValues() {
    assertThat(Arrays.stream(Effort.values()).map(Enum::name))
        .containsExactlyElementsOf(
            Arrays.stream(AskPolicyManagerRequest.Effort.values())
                .filter(e -> e != AskPolicyManagerRequest.Effort.UNRECOGNIZED)
                .map(Enum::name)
                .toList());
  }

  @Test
  void ourChatAgentProto_isTfLabsFile_withOnlyTheCaseManagerPartsLeftOut() throws IOException {
    // Their file, minus the Case Manager import, rpc and payload arm, must appear in ours line for
    // line (ours adds comments and the reservation of the Case Manager arm in between).
    List<String> theirs =
        Files.readAllLines(Path.of("docs/orchestrator/v1/chat_agent.proto")).stream()
            .map(String::strip)
            .filter(line -> !line.isEmpty() && !line.startsWith("//"))
            .filter(line -> !line.contains("case_manager") && !line.contains("CaseManager"))
            .toList();
    List<String> ours =
        Files.readAllLines(Path.of("src/main/proto/orchestrator/v1/chat_agent.proto")).stream()
            .map(String::strip)
            .filter(line -> !line.isEmpty() && !line.startsWith("//"))
            .filter(line -> !line.startsWith("reserved"))
            .toList();
    assertThat(ours).containsExactlyElementsOf(theirs);
  }
}
