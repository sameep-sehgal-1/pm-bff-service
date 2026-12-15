package com.pmbotservice.mlagent;

import io.grpc.CallCredentials;
import io.grpc.Metadata;
import io.grpc.Status;
import java.util.concurrent.Executor;

/**
 * Per-call gRPC credentials that attach metadata headers (such as {@code authorization}) — the
 * standard grpc-java mechanism for request-scoped auth. A new instance is created for each call
 * (via {@code stub.withCallCredentials(...)}, which returns a new stub and leaves the shared one
 * untouched), so credentials are never held by the shared channel, stub, or any singleton, and can
 * never be applied to another user's concurrent call.
 *
 * <p>Only metadata is added; the protobuf request is not touched. A server that doesn't read the
 * headers simply ignores them.
 *
 * <p>Tokens are never logged, and {@link #toString()} is redacted so they can't leak through gRPC's
 * own debug output of the call options.
 */
final class BearerTokenCallCredentials extends CallCredentials {

  static final Metadata.Key<String> AUTHORIZATION =
      Metadata.Key.of("authorization", Metadata.ASCII_STRING_MARSHALLER);

  private final String accessTokenHeaderValue;
  private final String harnessTokenHeaderValue;

  /**
   * Creates credentials with optional access token and Harness auth token.
   *
   * @param accessToken optional access token (Bearer token), may be null or blank
   * @param harnessAuthToken optional Harness auth token, may be null or blank
   */
  BearerTokenCallCredentials(String accessToken, String harnessAuthToken) {
    this.accessTokenHeaderValue =
        (accessToken != null && !accessToken.isBlank()) ? "Bearer " + accessToken : null;
    this.harnessTokenHeaderValue =
        (harnessAuthToken != null && !harnessAuthToken.isBlank())
            ? "Bearer " + harnessAuthToken
            : null;
  }

  /**
   * Creates credentials with only an access token (backward compatible constructor). This
   * constructor validates that the token is non-blank, maintaining backward compatibility.
   *
   * @param accessToken must be non-blank — callers decide whether a token exists at all, so an
   *     empty {@code "Bearer "} value can never be produced here
   */
  BearerTokenCallCredentials(String accessToken) {
    if (accessToken == null || accessToken.isBlank()) {
      throw new IllegalArgumentException("accessToken must not be blank");
    }
    this.accessTokenHeaderValue = "Bearer " + accessToken;
    this.harnessTokenHeaderValue = null;
  }

  @Override
  public void applyRequestMetadata(
      RequestInfo requestInfo, Executor appExecutor, MetadataApplier applier) {
    try {
      Metadata headers = new Metadata();
      if (accessTokenHeaderValue != null) {
        headers.put(AUTHORIZATION, accessTokenHeaderValue);
      }
      // Note: If both tokens are present, Harness token will override access token
      // (same header key). If only Harness token should be used, ensure access token is not set.
      if (harnessTokenHeaderValue != null) {
        headers.put(AUTHORIZATION, harnessTokenHeaderValue);
      }
      if (accessTokenHeaderValue != null || harnessTokenHeaderValue != null) {
        applier.apply(headers);
      } else {
        // No credentials to apply
        applier.apply(new Metadata());
      }
    } catch (RuntimeException ex) {
      // Deliberately not chaining ex: its message could echo the header value.
      applier.fail(
          Status.UNAUTHENTICATED.withDescription(
              "Could not attach authorization metadata (" + ex.getClass().getSimpleName() + ")"));
    }
  }

  @Override
  public String toString() {
    return "BearerTokenCallCredentials[<redacted>]";
  }
}
