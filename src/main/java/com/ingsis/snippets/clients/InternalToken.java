package com.ingsis.snippets.clients;

import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpHeaders;
import org.springframework.http.client.ClientHttpRequestInterceptor;

/**
 * The {@code X-Internal-Token} attached to every outbound call to Permission, Language and Assets
 * (HTTP and the WebSocket handshake to Language). The value is never logged.
 *
 * <ul>
 *   <li>Enabled (default): a blank {@code INTERNAL_API_TOKEN} stops the application at startup.
 *   <li>{@code INTERNAL_AUTH_ENABLED=false}: the token is optional (one WARN at startup); when it
 *       is set it is still sent, so a receiver that enforces it keeps working.
 * </ul>
 */
public final class InternalToken {

  public static final String HEADER = "X-Internal-Token";

  static final int RECOMMENDED_LENGTH = 32;

  private static final Logger log = LoggerFactory.getLogger(InternalToken.class);

  private final @Nullable String value;

  private InternalToken(@Nullable String value) {
    this.value = value;
  }

  /** Validates the configuration (fail fast) and builds the token. */
  public static InternalToken from(InternalAuthProperties properties) {
    String token = properties.token() == null ? "" : properties.token().strip();
    if (!properties.isEnabled()) {
      log.warn(
          "Internal auth is disabled (INTERNAL_AUTH_ENABLED=false): {}",
          token.isEmpty()
              ? "outbound calls carry no X-Internal-Token"
              : "X-Internal-Token is still sent because INTERNAL_API_TOKEN is set");
      return new InternalToken(token.isEmpty() ? null : token);
    }
    if (token.isEmpty()) {
      throw new IllegalStateException(
          "INTERNAL_API_TOKEN is required to call Permission, Language and Assets"
              + " (set INTERNAL_AUTH_ENABLED=false only for tests or local compose)");
    }
    if (token.length() < RECOMMENDED_LENGTH) {
      log.warn(
          "INTERNAL_API_TOKEN is shorter than {} characters; use a long random value",
          RECOMMENDED_LENGTH);
    }
    return new InternalToken(token);
  }

  /** A token for tests; {@code null} means none. */
  public static InternalToken of(@Nullable String value) {
    return new InternalToken(value == null || value.isBlank() ? null : value.strip());
  }

  public boolean isPresent() {
    return value != null;
  }

  /** Sets the header (replacing any previous value) when there is a token. */
  public void applyTo(HttpHeaders headers) {
    if (value != null) {
      headers.set(HEADER, value);
    }
  }

  /** Adds the header to every request of a {@code RestClient}. */
  public ClientHttpRequestInterceptor interceptor() {
    return (request, body, execution) -> {
      applyTo(request.getHeaders());
      return execution.execute(request, body);
    };
  }

  @Override
  public String toString() {
    return value == null ? "InternalToken[none]" : "InternalToken[***]";
  }
}
