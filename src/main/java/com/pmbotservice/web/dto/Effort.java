package com.pmbotservice.web.dto;

import io.swagger.v3.oas.annotations.media.Schema;

/**
 * Which model tier answers the question — the ML Agent contract's {@code
 * AskPolicyManagerRequest.Effort}, with the same value names. The agent maps each tier to a model;
 * which model that is may change without a contract change. Omitting it (or sending {@link
 * #EFFORT_UNSPECIFIED}) uses the agent's default model.
 */
@Schema(
    description =
        "Optional model tier for this turn. Omit (or EFFORT_UNSPECIFIED) for the agent's default"
            + " model.")
public enum Effort {
  EFFORT_UNSPECIFIED,
  EFFORT_MEDIUM,
  EFFORT_HIGH,
  EFFORT_PRO
}
