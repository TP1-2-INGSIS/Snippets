package com.ingsis.snippets.clients;

import static com.github.tomakehurst.wiremock.client.WireMock.get;
import static com.github.tomakehurst.wiremock.client.WireMock.okJson;
import static com.github.tomakehurst.wiremock.client.WireMock.serverError;
import static com.github.tomakehurst.wiremock.core.WireMockConfiguration.wireMockConfig;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.github.tomakehurst.wiremock.junit5.WireMockExtension;
import com.ingsis.snippets.clients.language.LanguageClient;
import com.ingsis.snippets.common.error.DownstreamException;
import com.ingsis.snippets.common.error.ServiceUnavailableException;
import java.io.IOException;
import java.net.ConnectException;
import java.net.URI;
import java.time.Duration;
import java.util.List;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.RegisterExtension;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.client.ClientHttpRequestExecution;
import org.springframework.http.client.ClientHttpResponse;
import org.springframework.mock.http.client.MockClientHttpRequest;
import org.springframework.mock.http.client.MockClientHttpResponse;

/** Log of every outbound call: format, levels, MDC, no secrets, and no effect on the call. */
class DownstreamLogInterceptorTest {

  @RegisterExtension
  static WireMockExtension server =
      WireMockExtension.newInstance().options(wireMockConfig().dynamicPort()).build();

  private ListAppender<ILoggingEvent> appender;
  private Logger root;
  private Level previousLevel;

  @BeforeEach
  void attach() {
    // Only this interceptor's logger: at root DEBUG the JDK's own HTTP client (bridged by other
    // tests) logs request headers, which is noise here and not something this class controls.
    root = (Logger) LoggerFactory.getLogger(DownstreamLogInterceptor.class);
    previousLevel = root.getLevel();
    root.setLevel(Level.DEBUG);
    appender = new ListAppender<>();
    appender.start();
    root.addAppender(appender);
    MDC.clear();
  }

  @AfterEach
  void detach() {
    root.detachAppender(appender);
    root.setLevel(previousLevel);
    MDC.clear();
  }

  private List<String> messages() {
    return appender.list.stream().map(ILoggingEvent::getFormattedMessage).toList();
  }

  private ILoggingEvent event(String prefix) {
    return appender.list.stream()
        .filter(e -> e.getFormattedMessage().startsWith(prefix))
        .findFirst()
        .orElseThrow(() -> new AssertionError(prefix + " not logged: " + messages()));
  }

  private static MockClientHttpRequest request(HttpMethod method, String uri) {
    return new MockClientHttpRequest(method, URI.create(uri));
  }

  @Test
  void aSuccessfulCallIsLoggedAtInfoWithServiceMethodPathStatusAndDuration() throws IOException {
    DownstreamLogInterceptor interceptor = new DownstreamLogInterceptor("Permission Service");
    ClientHttpRequestExecution execution = mock(ClientHttpRequestExecution.class);
    ClientHttpResponse ok = new MockClientHttpResponse(new byte[0], HttpStatus.OK);
    when(execution.execute(any(), any())).thenReturn(ok);

    ClientHttpResponse response =
        interceptor.intercept(
            request(HttpMethod.GET, "http://p/permissions/abc"), new byte[0], execution);

    assertThat(response).isSameAs(ok);
    ILoggingEvent e = event("downstream.call");
    assertThat(e.getLevel()).isEqualTo(Level.INFO);
    assertThat(e.getFormattedMessage())
        .matches(
            "downstream.call service=permission method=GET path=/permissions/abc status=200"
                + " durationMs=\\d+");
    assertThat(e.getMDCPropertyMap())
        .containsEntry("downstreamService", "permission")
        .containsEntry("downstreamStatus", "200");
    assertThat(MDC.getCopyOfContextMap()).isNullOrEmpty();
  }

  @Test
  void aServerErrorResponseIsAWarnAndAClientErrorIsNot() throws IOException {
    DownstreamLogInterceptor interceptor = new DownstreamLogInterceptor("Assets Service");
    ClientHttpRequestExecution execution = mock(ClientHttpRequestExecution.class);
    when(execution.execute(any(), any()))
        .thenReturn(new MockClientHttpResponse(new byte[0], HttpStatus.NOT_FOUND))
        .thenReturn(new MockClientHttpResponse(new byte[0], HttpStatus.BAD_GATEWAY));

    interceptor.intercept(request(HttpMethod.GET, "http://a/v1/assets/1"), new byte[0], execution);
    interceptor.intercept(request(HttpMethod.GET, "http://a/v1/assets/1"), new byte[0], execution);

    assertThat(appender.list)
        .extracting(ILoggingEvent::getLevel, e -> e.getFormattedMessage().contains("status=404"))
        .contains(
            org.assertj.core.groups.Tuple.tuple(Level.INFO, true),
            org.assertj.core.groups.Tuple.tuple(Level.WARN, false));
    assertThat(messages()).anyMatch(m -> m.contains("service=assets") && m.contains("status=502"));
  }

  @Test
  void aConnectionFailureIsLoggedAndTheSameExceptionIsRethrown() throws IOException {
    DownstreamLogInterceptor interceptor = new DownstreamLogInterceptor("Language Service");
    ClientHttpRequestExecution execution = mock(ClientHttpRequestExecution.class);
    ConnectException refused = new ConnectException("Connection refused");
    when(execution.execute(any(), any())).thenThrow(refused);

    assertThatThrownBy(() ->
            interceptor.intercept(
                request(HttpMethod.POST, "http://l/languages/x/lint"), new byte[0], execution))
        .isSameAs(refused);

    ILoggingEvent e = event("downstream.failed");
    assertThat(e.getLevel()).isEqualTo(Level.WARN);
    assertThat(e.getFormattedMessage())
        .matches(
            "downstream.failed service=language method=POST path=/languages/x/lint"
                + " error=ConnectException durationMs=\\d+");
    assertThat(e.getFormattedMessage()).doesNotContain("refused");
  }

  @Test
  void anOpenBreakerIsLoggedAsRejectedAndTheSameExceptionIsRethrown() throws IOException {
    DownstreamLogInterceptor interceptor = new DownstreamLogInterceptor("Assets Service");
    ClientHttpRequestExecution execution = mock(ClientHttpRequestExecution.class);
    ServiceUnavailableException open = new ServiceUnavailableException("Assets Service is down");
    when(execution.execute(any(), any())).thenThrow(open);

    assertThatThrownBy(() ->
            interceptor.intercept(
                request(HttpMethod.GET, "http://a/v1/assets/1"), new byte[0], execution))
        .isSameAs(open);

    assertThat(event("downstream.rejected").getFormattedMessage())
        .matches(
            "downstream.rejected service=assets method=GET path=/v1/assets/1"
                + " reason=breaker-open durationMs=\\d+");
    assertThat(event("downstream.rejected").getLevel()).isEqualTo(Level.WARN);
  }

  @Test
  void theQueryStringIsNeverLogged() throws IOException {
    DownstreamLogInterceptor interceptor = new DownstreamLogInterceptor("Permission Service");
    ClientHttpRequestExecution execution = mock(ClientHttpRequestExecution.class);
    when(execution.execute(any(), any()))
        .thenReturn(new MockClientHttpResponse(new byte[0], HttpStatus.OK));

    interceptor.intercept(
        request(HttpMethod.GET, "http://p/users?search=ana.secreta@mail.com&limit=5"),
        new byte[0],
        execution);

    assertThat(String.join("\n", messages()))
        .contains("path=/users ")
        .doesNotContain("secreta")
        .doesNotContain("search=");
  }

  @Test
  void aFailureWhileLoggingNeverBreaksTheCall() throws IOException {
    DownstreamLogInterceptor interceptor = new DownstreamLogInterceptor("Language Service");
    ClientHttpRequestExecution execution = mock(ClientHttpRequestExecution.class);
    ClientHttpResponse broken =
        new MockClientHttpResponse(new byte[0], HttpStatus.OK) {
          @Override
          public org.springframework.http.HttpStatusCode getStatusCode() {
            throw new IllegalStateException("cannot read the status");
          }
        };
    when(execution.execute(any(), any())).thenReturn(broken);

    ClientHttpResponse response =
        interceptor.intercept(
            request(HttpMethod.GET, "http://l/languages"), new byte[0], execution);

    assertThat(response).isSameAs(broken);
  }

  @Test
  void throughTheRealClientTheCallsAndTheBreakerRejectionAreLogged() {
    server.stubFor(get("/languages").willReturn(serverError()));
    DownstreamBreakers breakers = WireMockClients.breakers();
    LanguageClient language =
        new ClientsConfiguration()
            .languageClient(
                org.springframework.web.client.RestClient.builder(),
                WireMockClients.properties(server.baseUrl(), Duration.ofMillis(300)),
                InternalToken.of(WireMockClients.INTERNAL_TOKEN),
                breakers);

    for (int i = 0; i < 5; i++) {
      assertThatThrownBy(language::languages).isInstanceOf(DownstreamException.class);
    }
    assertThatThrownBy(language::languages).isInstanceOf(ServiceUnavailableException.class);

    assertThat(messages())
        .filteredOn(m -> m.startsWith("downstream.call"))
        .hasSize(5)
        .allMatch(m -> m.contains("service=language") && m.contains("status=500"));
    assertThat(event("downstream.rejected").getFormattedMessage())
        .contains("service=language")
        .contains("reason=breaker-open");
    assertThat(String.join("\n", messages())).doesNotContain(WireMockClients.INTERNAL_TOKEN);
  }

  @Test
  void aHealthyRealCallIsLoggedWithItsStatus() {
    server.stubFor(get("/languages").willReturn(okJson("[]")));
    LanguageClient language = WireMockClients.language(server.baseUrl(), Duration.ofSeconds(2));

    language.languages();

    assertThat(event("downstream.call").getFormattedMessage())
        .startsWith("downstream.call service=language method=GET path=/languages status=200");
    assertThat(String.join("\n", messages())).doesNotContain(WireMockClients.INTERNAL_TOKEN);
  }
}
