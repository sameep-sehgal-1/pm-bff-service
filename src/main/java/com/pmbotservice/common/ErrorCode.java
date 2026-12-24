package com.pmbotservice.common;

/**
 * Stable machine-readable error codes used both in REST error bodies and in {@code service_error}
 * SSE events (failures originating in this backend or its transport — never the ML Agent's own
 * {@code error} event, whose {@code code} is forwarded untouched). Kept small and explicit rather
 * than surfacing raw exception messages to callers.
 */
public enum ErrorCode {
  VALIDATION_ERROR,
  NOT_FOUND,
  ML_AGENT_TIMEOUT,
  ML_AGENT_UNAVAILABLE,
  ML_AGENT_ERROR,
  CONCURRENCY_LIMIT_REACHED,
  UNAUTHORIZED,
  FORBIDDEN,
  DATALAYER_UNAVAILABLE,
  INTERNAL_ERROR
}
