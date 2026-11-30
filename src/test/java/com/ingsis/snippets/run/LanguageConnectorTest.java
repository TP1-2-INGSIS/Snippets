package com.ingsis.snippets.run;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.ingsis.snippets.clients.InternalToken;
import com.ingsis.snippets.clients.ServicesProperties;
import com.ingsis.snippets.clients.WireMockClients;
import com.ingsis.snippets.common.error.ServiceUnavailableException;
import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import java.net.URI;
import java.time.Duration;
import java.util.concurrent.CompletableFuture;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.web.socket.WebSocketHandler;
import org.springframework.web.socket.WebSocketHttpHeaders;
import org.springframework.web.socket.WebSocketSession;
import org.springframework.web.socket.client.WebSocketClient;

class LanguageConnectorTest {

  private final WebSocketClient client = mock(WebSocketClient.class);
  private final WebSocketHandler handler = mock(WebSocketHandler.class);

  private CircuitBreaker breaker = WireMockClients.breakers().language();

  private LanguageConnector connector(String url, InternalToken token) {
    ServicesProperties services = WireMockClients.properties(url, Duration.ofSeconds(1));
    return new LanguageConnector(services, token, breaker, client);
  }

  @Test
  void failedHandshakesOpenTheBreakerAndThenNoConnectionIsAttempted() {
    when(client.execute(eq(handler), any(WebSocketHttpHeaders.class), any(URI.class)))
        .thenReturn(CompletableFuture.failedFuture(new java.io.IOException("refused")));
    LanguageConnector connector = connector("http://language:8080", InternalToken.of("t"));

    for (int i = 0; i < 5; i++) {
      assertThatThrownBy(() -> connector.connect("printscript", handler, null))
          .isInstanceOf(IllegalStateException.class);
    }
    assertThat(breaker.getState()).isEqualTo(CircuitBreaker.State.OPEN);
    assertThatThrownBy(() -> connector.connect("printscript", handler, null))
        .isInstanceOf(ServiceUnavailableException.class)
        .hasMessageContaining("Language Service is temporarily unavailable");
    verify(client, times(5)).execute(eq(handler), any(WebSocketHttpHeaders.class), any(URI.class));
  }

  @Test
  void handshakeCarriesTheRequestIdAndTheInternalToken() {
    WebSocketSession session = mock(WebSocketSession.class);
    when(client.execute(eq(handler), any(WebSocketHttpHeaders.class), any(URI.class)))
        .thenReturn(CompletableFuture.completedFuture(session));

    WebSocketSession opened =
        connector("http://language:8080", InternalToken.of("tok-123"))
            .connect("printscript", handler, "req-1");

    assertThat(opened).isSameAs(session);
    ArgumentCaptor<WebSocketHttpHeaders> headers =
        ArgumentCaptor.forClass(WebSocketHttpHeaders.class);
    ArgumentCaptor<URI> uri = ArgumentCaptor.forClass(URI.class);
    verify(client).execute(eq(handler), headers.capture(), uri.capture());
    assertThat(headers.getValue().getFirst("X-Internal-Token")).isEqualTo("tok-123");
    assertThat(headers.getValue().getFirst("X-Request-ID")).isEqualTo("req-1");
    assertThat(uri.getValue()).hasToString("ws://language:8080/languages/printscript/run");
  }

  @Test
  void withoutTokenOrRequestIdNoHeaderIsAdded() {
    when(client.execute(eq(handler), any(WebSocketHttpHeaders.class), any(URI.class)))
        .thenReturn(CompletableFuture.completedFuture(mock(WebSocketSession.class)));

    connector("http://language:8080", InternalToken.of(null)).connect("printscript", handler, null);

    ArgumentCaptor<WebSocketHttpHeaders> headers =
        ArgumentCaptor.forClass(WebSocketHttpHeaders.class);
    verify(client).execute(eq(handler), headers.capture(), any(URI.class));
    assertThat(headers.getValue().containsHeader("X-Internal-Token")).isFalse();
    assertThat(headers.getValue().containsHeader("X-Request-ID")).isFalse();
  }

  @Test
  void httpsBecomesWssAndTheLanguageIsEncoded() {
    assertThat(connector("https://lang.example.com", InternalToken.of(null)).languageUri("a b"))
        .hasToString("wss://lang.example.com/languages/a%20b/run");
  }

  @Test
  void unreachableLanguageIsAnIllegalState() {
    when(client.execute(eq(handler), any(WebSocketHttpHeaders.class), any(URI.class)))
        .thenReturn(CompletableFuture.failedFuture(new java.io.IOException("refused")));

    assertThatThrownBy(() ->
            connector("http://language:8080", InternalToken.of("t"))
                .connect("printscript", handler, null))
        .isInstanceOf(IllegalStateException.class)
        .hasMessage("Language service unreachable");
  }
}
