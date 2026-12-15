package com.pmbotservice.web.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.Size;

/**
 * What a Policy Manager question is about — forwarded as-is to the ML Agent's {@code
 * AskPolicyManagerRequest.PolicyContext} (see {@code
 * src/main/proto/orchestrator/v1/policy_manager.proto}). This backend never resolves a default or
 * checks that the policy set exists. A blank {@code policySetId} means "not supplied" and is
 * normalized to {@code null}.
 */
@Schema(description = "Policy context of the question.")
public record PolicyContext(
    @Size(max = 200, message = "policyContext.policySetId must be at most 200 characters")
        @Schema(
            description = "Optional identifier of the policy set the question is about.",
            example = "baseline-01")
        String policySetId) {

  public PolicyContext {
    policySetId = policySetId != null && policySetId.isBlank() ? null : policySetId;
  }
}
