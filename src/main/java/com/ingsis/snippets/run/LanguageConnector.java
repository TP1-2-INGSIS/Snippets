package com.ingsis.snippets.run;

import com.ingsis.snippets.clients.DownstreamBreakers;
import com.ingsis.snippets.clients.InternalToken;
import com.ingsis.snippets.clients.ResilienceInterceptor;
import com.ingsis.snippets.clients.ServicesProperties;
import com.ingsis.snippets.common.requestid.RequestId;
import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import jakarta.websocket.ContainerProvider;
import jakarta.websocket.WebSocketContainer;
import java.net.URI;
import java.util.concurrent.TimeUnit;
import org.jspecify.annotations.Nullable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;
import org.springframework.web.socket.WebSocketHandler;
import org.springframework.web.socket.WebSocketHttpHeaders;
import org.springframework.web.socket.WebSocketSession;
import org.springframework.web.socket.client.WebSocketClient;
import org.springframework.web.socket.client.standard.StandardWebSocketClient;
import org.springframework.web.util.UriComponentsBuilder;

/**
 * Opens the interactive-execution WebSocket to Language Service ({@code /languages/{language}/run})
 * for the run and test-run relays. The handshake carries {@code X-Request-ID} and {@code
 * X-Internal-Token}.
 */
@Component
class LanguageConnector {

  static final long CONNECT_TIMEOUT_SECONDS = 5;

  private final ServicesProperties services;
  private final InternalToken internalToken;
  private final CircuitBreaker breaker;
  private final WebSocketClient client;

  @Autowired
  LanguageConnector(
      ServicesProperties services, InternalToken internalToken, DownstreamBreakers breakers) {
    this(services, internalToken, breakers.language(), defaultClient());
  }

  LanguageConnector(
      ServicesProperties services,
      InternalToken internalToken,
      CircuitBreaker breaker,
      WebSocketClient client) {
    this.services = services;
    this.internalToken = internalToken;
    this.breaker = breaker;
    this.client = client;
  }

  private static WebSocketClient defaultClient() {
    WebSocketContainer container = ContainerProvider.getWebSocketContainer();
    container.setDefaultMaxTextMessageBufferSize(RunHandler.MAX_MESSAGE_BYTES);
    return new StandardWebSocketClient(container);
  }

  /**
   * Connects (waiting at most {@link #CONNECT_TIMEOUT_SECONDS}) through Language's circuit breaker:
   * a failed or timed-out handshake counts as a failure, and while the breaker is open no
   * connection is attempted.
   *
   * @throws IllegalStateException when Language can't be reached
   * @throws com.ingsis.snippets.common.error.ServiceUnavailableException when the breaker is open
   */
  WebSocketSession connect(String language, WebSocketHandler handler, @Nullable String requestId) {
    WebSocketHttpHeaders headers = new WebSocketHttpHeaders();
    if (requestId != null) {
      headers.add(RequestId.HEADER, requestId);
    }
    internalToken.applyTo(headers);
    URI uri = languageUri(language);
    if (!breaker.tryAcquirePermission()) {
      throw ResilienceInterceptor.unavailable(breaker);
    }
    long start = System.nanoTime();
    try {
      WebSocketSession session =
          client.execute(handler, headers, uri).get(CONNECT_TIMEOUT_SECONDS, TimeUnit.SECONDS);
      breaker.onSuccess(System.nanoTime() - start, TimeUnit.NANOSECONDS);
      return session;
    } catch (InterruptedException e) {
      breaker.releasePermission();
      Thread.currentThread().interrupt();
      throw new IllegalStateException("Interrupted while connecting to Language", e);
    } catch (Exception e) {
      breaker.onError(System.nanoTime() - start, TimeUnit.NANOSECONDS, e);
      throw new IllegalStateException("Language service unreachable", e);
    }
  }

  /** {@code http(s)://host:port} becomes {@code ws(s)://host:port/languages/{language}/run}. */
  URI languageUri(String language) {
    UriComponentsBuilder base = UriComponentsBuilder.fromUriString(services.language().url());
    String scheme = "https".equalsIgnoreCase(base.build().getScheme()) ? "wss" : "ws";
    return base.scheme(scheme)
        .path("/languages/{language}/run")
        .buildAndExpand(language)
        .encode()
        .toUri();
  }
}
