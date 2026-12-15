package com.pmbotservice.mlagent;

import java.util.List;

/**
 * Everything the ML Agent needs to answer a single user message, plus a few internal-only fields
 * ({@code messageId}/{@code correlationId}) used for our own logging/tracing. This is the boundary
 * contract between our orchestration logic and whatever the real ML Agent turns out to be — it must
 * remain stable across {@link MlAgentClient} implementations.
 *
 * <p>This is <b>not</b> the literal wire message sent to the real ML Agent — the real {@code
 * AskPolicyManager} RPC only wants a subset of these fields, shaped differently (a nested {@code
 * request_context} message, etc.). {@code GrpcMlAgentClient} owns that translation; this record is
 * the stable internal contract every {@link MlAgentClient} implementation (mock or real) is built
 * against.
 *
 * <p>This backend is a fully stateless pass-through: the real contract's only resumption mechanism
 * is the caller resending the full {@code history} on every request — there is no continuation
 * token or conversation id to echo back, and this service never assembles, stores, or replays a
 * transcript itself.
 *
 * <p>{@code operatorId} is the authenticated operator — the contract's {@code operator_id} — taken
 * as-is from the request body's optional {@code operatorId}; {@code null} when the caller sent
 * none.
 *
 * <p>{@code policyContext} is the Policy Manager context the question is about, or {@code null}
 * when the caller sent none. {@code effort} is the contract's {@code Effort} value name (e.g.
 * {@code "EFFORT_HIGH"}), or {@code null} for the agent's default model.
 *
 * <p>{@code accessToken} is the caller's BFF-issued token ({@code null} when the request isn't
 * authenticated). It is never part of the protobuf request — {@code GrpcMlAgentClient} sends it
 * only as {@code authorization} call metadata — and {@link #toString()} redacts it so it can't
 * reach a log line by accident.
 */
public record MlAgentRequest(
    String tenantId,
    String organization,
    List<HistoryTurn> history,
    String messageId,
    String operatorId,
    String correlationId,
    String requestId,
    String message,
    PolicyContext policyContext,
    String effort,
    String accessToken) {

  @Override
  public String toString() {
    return "MlAgentRequest[tenantId=%s, organization=%s, historyTurns=%d, messageId=%s,"
            .formatted(tenantId, organization, history == null ? 0 : history.size(), messageId)
        + " operatorId=%s, correlationId=%s, requestId=%s, policyContext=%s, effort=%s,"
            .formatted(operatorId, correlationId, requestId, policyContext, effort)
        + " accessTokenPresent=%s]".formatted(accessToken != null && !accessToken.isBlank());
  }

  /**
   * One turn of an explicit conversation transcript, forwarded to the ML Agent untouched. The real
   * contract's {@code ConversationTurn} is a {@code user}/ {@code agent} oneof rather than a {@code
   * role}/{@code content} pair — {@code GrpcMlAgentClient} owns translating {@code role} into the
   * right oneof arm; this shape is this backend's own stable internal representation, not the wire
   * format.
   */
  public record HistoryTurn(String role, String content) {}

  /**
   * The policy context, mirroring the contract's {@code AskPolicyManagerRequest.PolicyContext};
   * {@code null} when not supplied. {@code GrpcMlAgentClient} owns mapping it onto the wire
   * message.
   */
  public record PolicyContext(String policySetId) {}
}
