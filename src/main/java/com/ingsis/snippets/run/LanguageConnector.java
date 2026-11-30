package com.ingsis.snippets.run;

import com.ingsis.snippets.clients.InternalToken;
import com.ingsis.snippets.clients.ServicesProperties;
import com.ingsis.snippets.common.requestid.RequestId;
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
  private final WebSocketClient client;

  @Autowired
  LanguageConnector(ServicesProperties services, InternalToken internalToken) {
    this(services, internalToken, defaultClient());
  }

  LanguageConnector(
      ServicesProperties services, InternalToken internalToken, WebSocketClient client) {
    this.services = services;
    this.internalToken = internalToken;
    this.client = client;
  }

  private static WebSocketClient defaultClient() {
    WebSocketContainer container = ContainerProvider.getWebSocketContainer();
    container.setDefaultMaxTextMessageBufferSize(RunHandler.MAX_MESSAGE_BYTES);
    return new StandardWebSocketClient(container);
  }

  /**
   * Connects (waiting at most {@link #CONNECT_TIMEOUT_SECONDS}).
   *
   * @throws IllegalStateException when Language can't be reached
   */
  WebSocketSession connect(String language, WebSocketHandler handler, @Nullable String requestId) {
    WebSocketHttpHeaders headers = new WebSocketHttpHeaders();
    if (requestId != null) {
      headers.add(RequestId.HEADER, requestId);
    }
    internalToken.applyTo(headers);
    try {
      return client
          .execute(handler, headers, languageUri(language))
          .get(CONNECT_TIMEOUT_SECONDS, TimeUnit.SECONDS);
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      throw new IllegalStateException("Interrupted while connecting to Language", e);
    } catch (Exception e) {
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
