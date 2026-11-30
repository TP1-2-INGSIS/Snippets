package com.ingsis.snippets.clients;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.get;
import static com.github.tomakehurst.wiremock.client.WireMock.getRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.okJson;
import static com.github.tomakehurst.wiremock.client.WireMock.post;
import static com.github.tomakehurst.wiremock.client.WireMock.serverError;
import static com.github.tomakehurst.wiremock.client.WireMock.urlEqualTo;
import static com.github.tomakehurst.wiremock.core.WireMockConfiguration.wireMockConfig;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.github.tomakehurst.wiremock.junit5.WireMockExtension;
import com.ingsis.snippets.clients.language.LanguageClient;
import com.ingsis.snippets.common.error.DownstreamException;
import com.ingsis.snippets.common.error.ExecutionTimeoutException;
import com.ingsis.snippets.common.error.ServiceUnavailableException;
import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import java.io.IOException;
import java.net.ConnectException;
import java.net.SocketTimeoutException;
import java.net.URI;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.RegisterExtension;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.client.ClientHttpRequestExecution;
import org.springframework.http.client.ClientHttpResponse;
import org.springframework.mock.http.client.MockClientHttpRequest;
import org.springframework.mock.http.client.MockClientHttpResponse;
import org.springframework.web.client.RestClient;

/** Circuit breaker, failure classification and GET retry of the downstream clients. */
class ResilienceTest {

  private static final String LANGUAGES = "[]";

  @RegisterExtension
  static WireMockExtension server =
      WireMockExtension.newInstance().options(wireMockConfig().dynamicPort()).build();

  private final List<Map<String, Object>> events = new ArrayList<>();

  private DownstreamBreakers breakers;

  private LanguageClient language;

  @BeforeEach
  void setUp() {
    breakers =
        new DownstreamBreakers(
            ServicesProperties.BreakerSettings.DEFAULTS, (type, attrs) -> events.add(attrs));
    ServicesProperties properties =
        WireMockClients.properties(server.baseUrl(), Duration.ofMillis(300));
    language =
        new ClientsConfiguration()
            .languageClient(RestClient.builder(), properties, InternalToken.of("t"), breakers);
  }

  @Test
  void serverErrorsOpenTheBreakerAndThenItFailsFastWith503() {
    server.stubFor(get("/languages").willReturn(serverError()));

    for (int i = 0; i < 5; i++) {
      assertThatThrownBy(language::languages).isInstanceOf(DownstreamException.class);
    }

    assertThat(breakers.language().getState()).isEqualTo(CircuitBreaker.State.OPEN);
    assertThatThrownBy(language::languages)
        .isInstanceOf(ServiceUnavailableException.class)
        .hasMessage("Language Service is temporarily unavailable; try again in a few seconds");
    server.verify(5, getRequestedFor(urlEqualTo("/languages")));
    assertThat(events)
        .containsExactly(
            Map.of("service", "Language Service", "fromState", "CLOSED", "toState", "OPEN"));
    assertThat(breakers.permission().getState()).isEqualTo(CircuitBreaker.State.CLOSED);
  }

  @Test
  void readTimeoutsCountAsFailures() {
    server.stubFor(get("/languages").willReturn(okJson(LANGUAGES).withFixedDelay(1_000)));

    for (int i = 0; i < 5; i++) {
      assertThatThrownBy(language::languages).isInstanceOf(DownstreamException.class);
    }

    assertThat(breakers.language().getState()).isEqualTo(CircuitBreaker.State.OPEN);
  }

  @Test
  void languageExecutionTimeoutIsA422PassedThroughAndNeverOpensTheBreaker() {
    server.stubFor(
        post("/languages/printscript/test")
            .willReturn(
                aResponse()
                    .withStatus(422)
                    .withHeader("Content-Type", "application/json")
                    .withBody(
                        "{\"error\":\"EXECUTION_TIMEOUT\","
                            + "\"message\":\"Tiempo de ejecución agotado (10 s)\","
                            + "\"details\":[],\"diagnostics\":[]}")));

    for (int i = 0; i < 12; i++) {
      assertThatThrownBy(() -> language.test("printscript", "x", "1.1", List.of(), List.of()))
          .isInstanceOf(ExecutionTimeoutException.class)
          .hasMessage("Tiempo de ejecución agotado (10 s)");
    }

    assertThat(breakers.language().getState()).isEqualTo(CircuitBreaker.State.CLOSED);
    assertThat(breakers.language().getMetrics().getNumberOfFailedCalls()).isZero();
  }

  @Test
  void disabledBreakersNeverOpen() {
    DownstreamBreakers disabled =
        new DownstreamBreakers(
            new ServicesProperties.BreakerSettings(false, 50, 10, 5, Duration.ofSeconds(30), 3),
            (type, attrs) -> {});
    CircuitBreaker breaker = disabled.assets();

    for (int i = 0; i < 20; i++) {
      assertThat(breaker.tryAcquirePermission()).isTrue();
      breaker.onError(1, java.util.concurrent.TimeUnit.MILLISECONDS, new IOException("x"));
    }

    assertThat(breaker.getState()).isEqualTo(CircuitBreaker.State.DISABLED);
  }

  @Test
  void partialSettingsFallBackToTheDefaults() {
    ServicesProperties.BreakerSettings settings =
        new ServicesProperties.BreakerSettings(true, 0, 0, 0, null, 0);

    assertThat(settings).isEqualTo(ServicesProperties.BreakerSettings.DEFAULTS);
    assertThat(new ServicesProperties.RetrySettings(0, null))
        .isEqualTo(new ServicesProperties.RetrySettings(1, Duration.ofMillis(200)));
  }

  @Test
  void refusedGetIsRetriedOnceAndCountsAsOneCall() throws IOException {
    CircuitBreaker breaker = breakers.permission();
    ResilienceInterceptor interceptor =
        new ResilienceInterceptor(
            breaker, new ServicesProperties.RetrySettings(2, Duration.ofMillis(1)));
    ClientHttpRequestExecution execution = mock(ClientHttpRequestExecution.class);
    ClientHttpResponse ok = new MockClientHttpResponse(new byte[0], HttpStatus.OK);
    when(execution.execute(any(), any()))
        .thenThrow(new ConnectException("Connection refused"))
        .thenReturn(ok);

    ClientHttpResponse response =
        interceptor.intercept(request(HttpMethod.GET), new byte[0], execution);

    assertThat(response).isSameAs(ok);
    verify(execution, times(2)).execute(any(), any());
    assertThat(breaker.getMetrics().getNumberOfSuccessfulCalls()).isEqualTo(1);
    assertThat(breaker.getMetrics().getNumberOfFailedCalls()).isZero();
  }

  @Test
  void refusedGetGivesUpAfterTheLastAttempt() throws IOException {
    CircuitBreaker breaker = breakers.permission();
    ResilienceInterceptor interceptor =
        new ResilienceInterceptor(
            breaker, new ServicesProperties.RetrySettings(2, Duration.ofMillis(1)));
    ClientHttpRequestExecution execution = mock(ClientHttpRequestExecution.class);
    when(execution.execute(any(), any())).thenThrow(new ConnectException("Connection refused"));

    assertThatThrownBy(() -> interceptor.intercept(request(HttpMethod.GET), new byte[0], execution))
        .isInstanceOf(ConnectException.class);

    verify(execution, times(2)).execute(any(), any());
    assertThat(breaker.getMetrics().getNumberOfFailedCalls()).isEqualTo(1);
  }

  @Test
  void writesAndTimeoutsAreNeverRetried() throws IOException {
    ResilienceInterceptor interceptor =
        new ResilienceInterceptor(
            breakers.assets(), new ServicesProperties.RetrySettings(3, Duration.ofMillis(1)));
    ClientHttpRequestExecution refused = mock(ClientHttpRequestExecution.class);
    when(refused.execute(any(), any())).thenThrow(new ConnectException("Connection refused"));
    ClientHttpRequestExecution slow = mock(ClientHttpRequestExecution.class);
    when(slow.execute(any(), any())).thenThrow(new SocketTimeoutException("Read timed out"));

    assertThatThrownBy(() -> interceptor.intercept(request(HttpMethod.POST), new byte[0], refused))
        .isInstanceOf(ConnectException.class);
    assertThatThrownBy(() -> interceptor.intercept(request(HttpMethod.GET), new byte[0], slow))
        .isInstanceOf(SocketTimeoutException.class);

    verify(refused, times(1)).execute(any(), any());
    verify(slow, times(1)).execute(any(), any());
    assertThat(breakers.assets().getMetrics().getNumberOfFailedCalls()).isEqualTo(2);
  }

  @Test
  void unexpectedRuntimeErrorsReleaseThePermissionWithoutCounting() throws IOException {
    CircuitBreaker breaker = breakers.language();
    ResilienceInterceptor interceptor =
        new ResilienceInterceptor(breaker, ServicesProperties.RetrySettings.DEFAULTS);
    ClientHttpRequestExecution broken = mock(ClientHttpRequestExecution.class);
    when(broken.execute(any(), any())).thenThrow(new IllegalArgumentException("bad uri"));

    assertThatThrownBy(() -> interceptor.intercept(request(HttpMethod.GET), new byte[0], broken))
        .isInstanceOf(IllegalArgumentException.class);

    assertThat(breaker.getMetrics().getNumberOfBufferedCalls()).isZero();
  }

  private static MockClientHttpRequest request(HttpMethod method) {
    return new MockClientHttpRequest(method, URI.create("http://downstream/x"));
  }
}
