# DataLayer authentication

The service uses `outseer.datalayer.v1.UserAuthService` on a dedicated plaintext gRPC channel. Both calls send `authorization: Bearer <DATALAYER_INTERNAL_TOKEN>`. Pass only the raw secret in the environment. The agent token and incoming JWE are never used as DataLayer credentials. Plaintext carries passwords and the internal token. Use a trusted private transport with network encryption, such as a service mesh providing mTLS. Never log metadata, payloads or the binary error trailer.

## Contract

[auth.proto](../src/main/proto/datalayer/v1/auth.proto) uses the provider's `GetDetailsByUserIdRequest` and `UserDetailsResponse` messages. Confirm the inferred path `/outseer.datalayer.v1.UserAuthService/GetDetailsByUserId` because the message definitions omit the service declaration. Login field numbers still follow the integration guide's field order. Reflection is unnecessary.

1. `Login` receives the username and password on sign-in only. DataLayer owns credential verification and must reject inactive users and tenants. The documented success response has no status fields. The BFF expects UUIDs for user_id and tenant_id, a matching canonical username and a nonempty tenant_name. It returns the original REST shape and encrypts the identity in a local JWE.
2. For both protected requests and refresh, after local JWE verification, the BFF sends only `user_id` from the verified subject. The response must match the UUID, canonical username and tenant UUID in the token. Only `status=ACTIVE` is accepted. LOCKED and INACTIVE users are rejected. The optional last-login timestamp and the creation and update timestamps are metadata. They do not affect authentication.
3. The required `tenant` header must equal the verified tenant UUID. `X-Org-Id` remains optional forwarding metadata. The response does not expose tenant status. DataLayer must reject inactive tenants on login and lookup.

## Failures

Invalid credentials as documented by Login (UNAUTHENTICATED with Invalid credentials), a missing lookup record, an inactive membership or an identity mismatch produce HTTP 401. Incorrect tenant headers produce 403. Internal authorization failures, timeouts, unexpected or incomplete replies, and UNIMPLEMENTED produce 503. Clients receive no upstream descriptions or trailers. The BFF never falls back to a database or token-only authorization. DataLayer connections are lazy. A successful startup does not establish remote compatibility.

## Release checks

Set AUTH_ENABLED=true and configure the actual gRPC endpoint and internal token. Call sign-in using a test account, then submit a protected chat request with its JWE and returned tenant UUID. Verify revocation with DataLayer and confirm the next request fails. Test unavailable and unimplemented RPCs before rollout. The local gRPC fixture tests the local contract only.
