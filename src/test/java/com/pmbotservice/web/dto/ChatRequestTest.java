package com.pmbotservice.web.dto;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

class ChatRequestTest {

  @Test
  void blankPolicySetId_isNormalizedToNull() {
    assertThat(new PolicyContext("  ")).isEqualTo(new PolicyContext(null));
  }

  @Test
  void suppliedValues_areKeptAsIs() {
    ChatRequest request =
        new ChatRequest(
            null, null, "op-7", new PolicyContext("baseline-01"), Effort.EFFORT_PRO, "hello");

    assertThat(request.policyContext().policySetId()).isEqualTo("baseline-01");
    assertThat(request.effort()).isEqualTo(Effort.EFFORT_PRO);
    assertThat(request.operatorId()).isEqualTo("op-7");
  }

  @Test
  void blankOperatorId_isNormalizedToNull() {
    assertThat(new ChatRequest(null, null, " ", null, null, "hello").operatorId()).isNull();
  }
}
