# Policy Manager chat backend

This Java 21 Spring Boot service streams Policy Manager responses over WebFlux SSE. DataLayer owns accounts, credentials and tenant membership. The caller resends chat history for each turn. See the [chat guide](docs/CHAT_API_GUIDE.md), [architecture](docs/ARCHITECTURE.md) and [curl reference](docs/API_CURL_REFERENCE.md).

## Deployment

1. Enable authentication with `AUTH_ENABLED=true`. Configure the DataLayer gRPC host, port and internal token, plus separate access and refresh JWE keys. The BFF needs no database connection, JDBC driver, schema provisioning or database permissions.
2. Verify that DataLayer exposes **both** RPCs from [auth.proto](src/main/proto/datalayer/v1/auth.proto). The lookup uses the supplied `GetDetailsByUserIdRequest` and `UserDetailsResponse` messages. Confirm the inferred RPC name `GetDetailsByUserId` and the Login field numbers before deployment. See [integration notes](docs/DATALAYER_AUTH.md).
3. Apply TLS, sign-in throttling and network access controls at ingress. Keep operational endpoints on a restricted network.
4. Run `./mvnw clean verify` or `.\mvnw.cmd clean verify` on Windows. Start with `java -jar target/PM-BotService-0.0.1-SNAPSHOT.jar`. Use `ML_AGENT_MODE=mock` for local SSE testing. The default is `grpc`. Check the configured agent host, port and Harness token before deployment.

### Configuration

[application.yml](src/main/resources/application.yml) supplies the defaults. Set `SPRING_PROFILES_ACTIVE` to `development`, `staging` or `production` (default). Development permits localhost browser origins. Staging adjusts tracing sampling. Explicitly set AUTH_ENABLED=true for a secured deployment.

| Variables | Meaning and defaults |
|---|---|
| `AUTH_ENABLED` | Default true. Set false only for isolated local testing |
| `DATALAYER_GRPC_HOST`, `DATALAYER_GRPC_PORT` | Assumed defaults `data-layer`, `50051`. Override for your service |
| `DATALAYER_INTERNAL_TOKEN` | Required with authentication enabled. Inject the raw internal credential without the Bearer prefix |
| `DATALAYER_GRPC_TIMEOUT` | Per-RPC deadline, default 5s |
| `DATALAYER_GRPC_MAX_INBOUND_BYTES` | Default 2147483647 to match the server. Reduce for smaller auth replies if appropriate |
| `JWE_KEY` | Required standard Base64 encoding of 32 cryptographically random bytes |
| `JWE_REFRESH_KEY` | Independent Base64-encoded 32-byte random secret. Required when auth is enabled |
| `JWE_REFRESH_LIFETIME`, `JWE_REFRESH_AUDIENCE`, `JWE_REFRESH_COOKIE` | 8h, pm-refresh, refresh_token |
| `JWE_ALGORITHM`, `JWE_ENCRYPTION` | Only `dir` and `A256GCM` are accepted. Invalid settings fail startup |
| `JWE_ISSUER`, `JWE_AUDIENCE`, `JWE_LIFETIME` | pm-bff-service, pm-chat, 15m. Use distinct issuers, audiences and keys across environments |
| `AUTH_HEADER`, `AUTH_PREFIX` | Authorization, Bearer |
| `SERVER_PORT`, `CONTEXT_PATH`, `API_BASE_PATH` | 8081, empty, /back-office-ai-pm. The API prefix applies to controllers only |
| `SWAGGER_PATH`, `OPENAPI_PATH` | /swagger-ui.html, /v3/api-docs |
| `CORS_ALLOWED_ORIGINS`, `LOG_LEVEL_COM_PMBOTSERVICE` | Comma-separated trusted browser origins, INFO |
| `ML_AGENT_GRPC_HOST`, `ML_AGENT_GRPC_PORT` | agentic-pm-harness, 9096 |

Generate a key with a secure random source such as `openssl rand -base64 32` directly into a secret store. Inject it at runtime into every replica in the same trust domain. Anyone holding this symmetric key can mint tokens. Never commit it, send it to the browser or log it. Replacing it invalidates all outstanding tokens. Coordinate rollout and clock synchronization across replicas.

## Operations

Build the container with `docker build -t pm-bot-service .`. The multi-stage build generates protobuf sources and packages the application on JDK 21. The runtime uses an unprivileged JRE user. Inject the required environment variables when launching the container and use a database address reachable from inside its network.

The authenticated `/actuator/prometheus` endpoint exposes `chat.requests.total`, `chat.requests.active`, `ml.requests.total`, `ml.stream.active`, `ml.stream.duration`, `ml.first_response.latency`, SSE connection counts and Resilience4j metrics. Set `TRACING_SAMPLING_PROBABILITY` to adjust OpenTelemetry sampling. MDC includes trace, span, tenant and correlation IDs.

Tune the agent with `ML_AGENT_FIRST_RESPONSE_TIMEOUT`, `ML_AGENT_IDLE_TIMEOUT`, `ML_AGENT_CIRCUIT_BREAKER_ENABLED`, `MAX_CHAT_MESSAGE_LENGTH` and `MAX_CHAT_STREAM_DURATION`. The `SEND_HARNESS_AUTH_TOKEN_ENABLED` flag controls the separate `HARNESS_GRPC_AUTH_TOKEN` secret. On graceful shutdown the default phase timeout is 300 seconds.

## Authentication

Set `auth.enabled` in `application.yml` or override it with `AUTH_ENABLED` and restart. Use `true` for normal JWE authentication.

Set `AUTH_ENABLED=false` only for isolated local testing. The server binds to loopback, disables sign-in, hides JWE in Swagger and denies Actuator access. Chat accepts a single required `tenant` header and optional `X-Org-Id` without a token. The tenant is unverified. No DataLayer auth client is created. Do not expose this mode through a proxy or tunnel and use `ML_AGENT_MODE=mock` to avoid sending unverified data to a live agent.

Public `POST /back-office-ai-pm/api/v1/signin` accepts an existing username and password. It requires no token or tenant header. Usernames accept 3 to 150 ASCII letters, digits or `._@+-`. Passwords must fit in 72 UTF-8 bytes. DataLayer Login verifies the credentials. The BFF issues a JWE using the canonical user and tenant IDs returned by that RPC. It never creates users.

```json
{"username":"alex","password":"example-only-passphrase"}
```

A successful sign-in returns HTTP 200. The token below is a placeholder.

```json
{"username":"alex","tenantName":"Example Bank","tenantId":"a38e0adb-a032-44ee-940a-c6df54c9efae","token":"<compact JWE>","expiresIn":900}
```

Nimbus creates an RFC 7516 compact encrypted JWT using direct symmetric key management and authenticated AES-GCM encryption. The authentication tag protects the encrypted claims and protected header. The service verifies `iss`, `aud`, `sub` (user UUID), `username`, `tenant_id`, `iat`, `exp` and `jti`. The token is a bearer credential. Keep it out of URLs, logs and persistent browser storage. Use the refresh cookie after access expiry. Tokens issued before the token_type claim was introduced require a new sign-in.

Open `/swagger-ui.html` and select **Authentication** and call `POST /api/v1/signin`. Choose **Authorize** and paste the token alone for the default bearer scheme. Supply `tenant` (returned UUID) on each protected operation. For curl send `Authorization: Bearer <token>` and `tenant`. Chat forwards an optional nonblank `X-Org-Id` to the ML Agent as caller-supplied metadata. It has no effect on authentication or authorization. OpenAPI JSON is public at `/v3/api-docs`. Actuator endpoints require the same credentials. Use authenticated probes for health details. The Docker liveness check only verifies HTTP responsiveness through the expected 401 response.

Spring Security runs statelessly with a no-op WebFlux security context repository and request cache. The filter rejects requests before SSE begins. User deactivation takes effect on the next request. DataLayer must reject inactive tenants because its response contains only user status. The downstream agent never receives the frontend JWE. Configure separate Harness credentials when required.

| HTTP | Cause |
|---|---|
| 400 | Invalid request or password length |
| 401 | Invalid credentials, missing, invalid or expired token, unknown or inactive account, inactive tenant or stale membership |
| 403 | Missing or conflicting tenant |
| 503 | DataLayer unavailable, incompatible response or internal credential failure |

Errors contain `errorCode`, `message`, `correlationId` and `timestamp`. Use `X-Correlation-Id` to trace a request. Failures after streaming begins follow the SSE contract below.

## Refresh and logout

Sign-in sets a host-only `Secure; HttpOnly; SameSite=Strict` cookie scoped to the configured API prefix and `/api/v1`. Use HTTPS. Keep the access token in memory. The refresh token never appears in the response JSON. Use two independent 256-bit keys and distinct audiences. Configure the same pair on all replicas. Both lifetimes must be positive whole seconds and refresh must last longer than access.

| Request | Required input | Success |
|---|---|---|
| `POST /api/v1/signin` | JSON username and password | 200 with identity, token, expiresIn and Set-Cookie |
| `POST /api/v1/refresh` | Cookie and `X-CSRF-Protection: 1` | 200 with token and expiresIn in seconds |
| `POST /api/v1/logout` | `X-CSRF-Protection: 1` | 204 with expired cookie, even if missing or expired |

Prepend the API base path. Refresh and logout need no access token or tenant header. Each refresh verifies the refresh JWE and calls DataLayer GetDetailsByUserId to check the current user ID, username, tenant UUID and ACTIVE status. The original cookie is reused. The access lifetime defaults to 15 minutes and is capped at the original eight-hour deadline. There is no sliding extension. Invalid cookies and revoked membership return 401, missing CSRF headers return 403 and DataLayer outages return 503.

Use the [browser client example](docs/chat-client.mjs) for automatic refresh on the first 401 and one retry. The BFF cannot refresh a browser token without a client request. Return to sign-in if refresh returns 401. A 503 is transient. The example does not restart a running SSE stream. For a different frontend origin, set `CORS_ALLOWED_ORIGINS` to explicit trusted origins and use `credentials: "include"` for sign-in, refresh and logout. Wildcards are ignored on these routes. Strict cookies require a same-site frontend.

**Stateless limitation.** Logout clears the browser cookie. Clear the access token in the frontend too. Copied tokens can be replayed until expiration while membership remains active. There is no per-device revocation, reuse detection or refresh token rotation. Protect the keys and use short lifetimes appropriate to your environment.

## Tests

The Maven suite starts a loopback gRPC UserAuthService test server. It needs no external database, internal token or live DataLayer. Run `./mvnw clean verify`. Contract compatibility still requires a test against the deployed service.

## SSE event contract (FE ↔ BE)

**The ML Agent's response is streamed to the frontend as-is.** This backend doesn't
rename events or fields, reshape payloads, or add a wrapper. Each ML Agent team
`AnswerEvent` (`src/main/proto/orchestrator/v1/chat_agent.proto`) becomes one SSE event:

- `event:` is the name of the `AnswerEvent` oneof field that is set: `chunk`,
  `tool_call`, `tool_result`, `payload`, `done`, `error`, `ping`, `component`. It's read from the
  protobuf descriptor, not hard-coded, so a new arm added to the contract flows
  through under its own name.
- `data:` is the whole `AnswerEvent` in the canonical proto3 JSON mapping
  (`JsonFormat`), with the **original `.proto` field names and nesting**, enums as
  their proto names, and fields at their default value still printed. Per that mapping,
  `int64` fields are JSON strings.
- `id:` is a 0-based frame counter, the only thing this backend adds (SSE transport).

```
event:tool_call
data:{"tool_call":{"tool_call_id":"t-1","name":"getPolicySet","args_json":"{\"policySetId\":\"baseline-01\"}"}}

event:tool_result
data:{"tool_result":{"tool_call_id":"t-1","status":"STATUS_OK","ms":"42","row_count":"12"}}

event:chunk
data:{"chunk":{"delta":"I recommend a new policy that sends those payments to review."}}

event:payload
data:{"payload":{"policy_manager_answer_payload":{"recommendation":{"change_type":"CHANGE_TYPE_NEW","title":"...","description":"...","rationale":"...","policy":{"channels":["MOBILE"],"event_types":["PAYMENT"],"condition_groups":[{"join":"JOIN_ALL","conditions":[{"fact":"transaction.amount","fact_display_name":"transaction.amount","operator":"GREATER_THAN","operator_display_name":"Greater than","value":"5000.00"}]}],"action":{"type":"REVIEW","display_name":"Review"}}}}}}

event:done
data:{"done":{"stop_reason":"STOP_REASON_COMPLETED","latency_ms":"1800","tokens_in":"12","tokens_out":"140"}}
```

Every ML Agent event type is forwarded, including `ping` (a keepalive, harmless to
ignore) and the agent's own model-level `error` (`{"error":{"code":...,"retryable":...}}`),
which is never converted into a backend error. Events with an unset or unrecognised
`event` oneof, and components with an unset or unrecognised inner `component` oneof,
are ignored per contract.

Zero or more `component` events may arrive anywhere in the turn:
`{"component":{"policy_recommendation":{...}}}`. Each contains the same complete
recommendation structure used by the payload. Render each where it arrives between
text blocks; do not wait for `done` or replace earlier components. A terminal agent
`error` voids all text, payload and components already received for that turn.

| Event | Source | Payload |
|---|---|---|
| `chunk`, `tool_call`, `tool_result`, `payload`, `done`, `error`, `ping`, `component` | ML Agent, verbatim | the `AnswerEvent` as proto3 JSON (see above) |
| `service_error` | this backend | `{ messageId, errorCode, errorMessage, timestamp }`, terminal. Only for failures that produced no agent event: unreachable/timed-out/gRPC-rejected agent, circuit breaker, bulkhead, message-length check |

Every stream ends with exactly one of `done`, `error`, or `service_error`. The full
frontend-facing walkthrough is in [`docs/CHAT_API_GUIDE.md`](docs/CHAT_API_GUIDE.md)
§5–§8.

## Resilience behavior

| Concern | Mechanism | Where |
|---|---|---|
| First-response / idle-stream timeout | one `Flux.timeout(...)` operator, two independently configurable durations, client-agnostic | `ChatOrchestrationService` |
| Total request timeout (absolute ceiling, active or not) | `withTotalDeadline` helper | `ChatOrchestrationService` |
| Circuit breaker | resilience4j `CircuitBreakerOperator`, re-checked on every retry | `ChatOrchestrationService` / `ResilienceConfig` |
| Bulkhead (max concurrent ML calls) | resilience4j `BulkheadOperator`, re-acquired on every retry | `ChatOrchestrationService` / `ResilienceConfig` |
| Retry | Reactor's own `Retry.backoff` (exponential + jitter); only for connection-level/transient failures, **never** once any content has streamed | `ChatOrchestrationService#isRetryable` |
| Cancellation | native `Flux` cancellation propagation on client disconnect, bridged all the way down to a gRPC `ClientCallStreamObserver#cancel(...)` | end-to-end |
| Backpressure | true reactive demand propagation (gRPC's own manual flow control ↔ Reactor demand; `delayElements`/pull-based mock) — no unbounded buffer anywhere | end-to-end |

No separate connect/response-header timeout knob exists at the gRPC layer — no
client-side gRPC deadline is set at all (`GrpcMlAgentClient`), so the
first-response/idle timeout above is the single, client-agnostic timeout authority
(see `docs/ARCHITECTURE.md §8`).

Every failure that occurs **after** the SSE response has committed (200,
`text/event-stream`) and has no ML Agent event of its own — a circuit-breaker
rejection, a bulkhead rejection, a timeout, or a transport-level ML Agent failure —
surfaces as a `service_error` SSE event on the same stream, never a different HTTP
status; see architecture doc §4/§6. The ML Agent's own `error` event is simply
forwarded.
