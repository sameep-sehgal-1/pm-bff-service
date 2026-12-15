package com.pmbotservice.mlagent;

import java.util.Locale;

/**
 * Behaviors {@link MockMlAgentClient} can simulate, selected by a keyword anywhere in the analyst's
 * message text (e.g. {@code "trigger:timeout"}). Keeping the trigger in the message body — rather
 * than a separate mock-only request field — keeps the public request contract identical to what the
 * real ML Agent will eventually receive, while still making every failure mode trivially
 * reproducible from Swagger or curl.
 */
public enum MockScenario {
  /** A {@code CHANGE_TYPE_NEW} recommendation with a structured policy — the default. */
  SUCCESS(null),
  SLOW("trigger:slow"),
  TIMEOUT("trigger:timeout"),
  ERROR("trigger:error"),
  /** The agent's own in-stream {@code error} event (model-level), as opposed to {@link #ERROR}. */
  AGENT_ERROR("trigger:agent-error"),
  EMPTY("trigger:empty"),
  /** A {@code CHANGE_TYPE_NO_CHANGE} recommendation: rationale only, no policy. */
  NO_CHANGE("trigger:no-change"),
  /** The agent asks the operator for more information: text only, no payload. */
  NEEDS_INPUT("trigger:needs-input"),
  /** The agent answers a question without recommending: text only, no payload. */
  ANSWER("trigger:answer"),
  REJECTED("trigger:rejected");

  private final String keyword;

  MockScenario(String keyword) {
    this.keyword = keyword;
  }

  public static MockScenario fromPrompt(String prompt) {
    if (prompt == null) {
      return SUCCESS;
    }
    String lower = prompt.toLowerCase(Locale.ROOT);
    for (MockScenario scenario : values()) {
      if (scenario.keyword != null && lower.contains(scenario.keyword)) {
        return scenario;
      }
    }
    return SUCCESS;
  }
}
