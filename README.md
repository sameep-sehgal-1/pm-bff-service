# Policy Manager chat backend

This Java 21 Spring Boot service streams Policy Manager responses over WebFlux SSE. PostgreSQL stores accounts and tenants. The caller resends chat history for each turn. See the [chat guide](docs/CHAT_API_GUIDE.md), [architecture](docs/ARCHITECTURE.md) and [curl reference](docs/API_CURL_REFERENCE.md).

## Deployment

1. For a fresh installation in the configured PostgreSQL 13+ database, manually run [docs/provision.sql](docs/provision.sql) as the schema owner. For example, run `psql -X -v ON_ERROR_STOP=1 -d datalayer -f docs/provision.sql`. Existing objects are skipped. Section 5 contains commented demo inserts for local use only. Check constraints on previously created tables separately.
2. Provision an ACTIVE tenant and existing ACTIVE users with tenant-scoped usernames and BCrypt hashes. The runtime role only needs CONNECT, USAGE on `core` and SELECT on both tables. Account provisioning and password changes happen outside this application.
3. Apply TLS, sign-in throttling and network access controls at ingress. Keep operational endpoints on a restricted network.
4. Run `./mvnw clean verify` or `.\mvnw.cmd clean verify` on Windows. Start with `java -jar target/PM-BotService-0.0.1-SNAPSHOT.jar`. Use `ML_AGENT_MODE=mock` for local SSE testing. The default is `grpc`. Check the configured agent host, port and Harness token before deployment.

**The application executes no DDL.** Hibernate uses `ddl-auto: none`, SQL initialization is disabled and no migration tool runs. The SQL file is outside the application resources. Before Hibernate initializes, the service validates connectivity, catalog, schema and both tables using a read-only JDBC connection and metadata. Errors stop startup with `Database connectivity or metadata failure`, `Unexpected database, expected datalayer`, `Missing schema core`, `Missing table core.tenants` or `Missing table core.users`. Availability checks do not validate column definitions or repair drift.

### Data model

- `core.tenants` has a UUID `tenant_id`, `tenant_name`, unique `tenant_code`, `status` and `created_at`. The API displays the name and returns the UUID.
- `core.users` stores `user_id` and `tenant_id` UUIDs, a case-insensitive username unique within its tenant, optional first, middle and last names, a BCrypt hash in `password_hash` (TEXT), optional `email` (254 characters), `role` (100 characters, default ADMIN) and `status` (ACTIVE by default, INACTIVE or LOCKED). Only ACTIVE users in ACTIVE tenants can authenticate. Role is stored as account metadata and grants no additional permissions in this service.
- `Tenant.users` and `Account.tenant` are lazy one-to-many and many-to-one associations. A single projection query checks current membership without loading credential hashes or the user collection.

### Configuration

[application.yml](src/main/resources/application.yml) supplies the defaults. Set `SPRING_PROFILES_ACTIVE` to `development`, `staging` or `production` (default). Development permits localhost browser origins. Staging adjusts tracing sampling. Authentication defaults to enabled in every profile.

| Variables | Meaning and defaults |
|---|---|
| `DB_USERNAME`, `DB_PASSWORD` | Required runtime credentials from the secret manager |
| `DB_HOST`, `DB_PORT`, `DB_NAME`, `DB_SCHEMA` | data-layer-db, 5436, datalayer, core. Entity mappings require core |
| `DB_URL`, `DB_DRIVER` | Override the composed JDBC URL or PostgreSQL driver. Keep credentials separate. Use `sslmode=verify-full` and trusted CA certificates for remote PostgreSQL |
| `DB_TIMEOUT_MS`, `DB_MIN_IDLE`, `DB_MAX_POOL`, `DB_VALIDATION_SECONDS` | 5000, 1, 10, 3 |
| `JWE_KEY` | Required standard Base64 encoding of 32 cryptographically random bytes |
| `JWE_ALGORITHM`, `JWE_ENCRYPTION` | Only `dir` and `A256GCM` are accepted. Invalid settings fail startup |
| `JWE_ISSUER`, `JWE_AUDIENCE`, `JWE_LIFETIME` | pm-bff-service, pm-chat, 15m. Use distinct issuers, audiences and keys across environments |
| `AUTH_HEADER`, `AUTH_PREFIX`, `BCRYPT_COST` | Authorization, Bearer, 12 |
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

Set `auth.enabled` in `application.yml` or override it with `AUTH_ENABLED` and restart. Use `true` (default) for normal JWE authentication.

Set `AUTH_ENABLED=false` only for isolated local testing. The server binds to loopback, disables sign-in, hides JWE in Swagger and denies Actuator access. Chat accepts a single required `tenant` header and optional `X-Org-Id` without a token. The tenant is unverified. Database startup validation still runs. Do not expose this mode through a proxy or tunnel and use `ML_AGENT_MODE=mock` to avoid sending unverified data to a live agent.

Public `POST /back-office-ai-pm/api/v1/signin` accepts an existing username and password. It requires no token or tenant header. Usernames accept 3 to 150 ASCII letters, digits or `._@+-`. Sign-in compares usernames case-insensitively across all tenants and preserves the stored spelling in the response and token. The password must fit in 72 UTF-8 bytes. Different tenants may share a username. Sign-in requires exactly one active account matching both username and password. Ambiguous credentials return 401. The matching account supplies the tenant UUID and name. It never creates users.

```json
{"username":"alex","password":"example-only-passphrase"}
```

A successful sign-in returns HTTP 200. The token below is a placeholder.

```json
{"username":"alex","tenantName":"Example Bank","tenantId":"a38e0adb-a032-44ee-940a-c6df54c9efae","token":"<compact JWE>"}
```

Nimbus creates an RFC 7516 compact encrypted JWT using direct symmetric key management and authenticated AES-GCM encryption. The authentication tag protects the encrypted claims and protected header. The service verifies `iss`, `aud`, `sub` (user UUID), `username`, `tenant_id`, `iat`, `exp` and `jti`. The token is a bearer credential. Keep it out of URLs, logs and persistent browser storage. Sign in again after expiration to obtain a fresh token.

Open `/swagger-ui.html` and select **Authentication** and call `POST /api/v1/signin`. Choose **Authorize** and paste the token alone for the default bearer scheme. Supply `tenant` (returned UUID) on each protected operation. For curl send `Authorization: Bearer <token>` and `tenant`. Chat forwards an optional nonblank `X-Org-Id` to the ML Agent as caller-supplied metadata. It has no effect on authentication or authorization. OpenAPI JSON is public at `/v3/api-docs`. Actuator endpoints require the same credentials. Use authenticated probes for health details. The Docker liveness check only verifies HTTP responsiveness through the expected 401 response.

Spring Security runs statelessly with a no-op WebFlux security context repository and request cache. The filter rejects requests before SSE begins. Account or tenant deactivation takes effect on the next request. The downstream agent never receives the frontend JWE. Configure separate Harness credentials when required.

| HTTP | Cause |
|---|---|
| 400 | Invalid request or password length |
| 401 | Invalid credentials, missing, invalid or expired token, unknown or inactive account, inactive tenant or stale membership |
| 403 | Missing or conflicting tenant |
| 503 | Database unavailable |

Errors contain `errorCode`, `message`, `correlationId` and `timestamp`. Use `X-Correlation-Id` to trace a request. Failures after streaming begins follow the SSE contract below.

## Tests

The default suite provisions a test-only in-memory fixture before Spring starts. To repeat the integration suite on PostgreSQL, use an isolated disposable database named `outseer`, apply the manual script, and seed tenant UUID `a38e0adb-a032-44ee-940a-c6df54c9efae`, code `TEST`, name `Test bank` and status `ACTIVE`. Set `TEST_OUTSEER_URL` to that JDBC URL and supply `DB_USERNAME` and `DB_PASSWORD`. Tests insert users and tenants and temporarily disable an additional test tenant. Never point them at shared data.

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
