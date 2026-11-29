package com.ingsis.snippets.run;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.urlPathEqualTo;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.github.tomakehurst.wiremock.WireMockServer;
import com.github.tomakehurst.wiremock.core.WireMockConfiguration;
import com.ingsis.snippets.TestcontainersConfiguration;
import com.ingsis.snippets.clients.permission.PermissionAction;
import com.ingsis.snippets.clients.permission.PermissionCheck;
import com.ingsis.snippets.clients.permission.PermissionClient;
import com.ingsis.snippets.clients.permission.PermissionRole;
import com.ingsis.snippets.snippet.model.Snippet;
import com.ingsis.snippets.snippet.repository.SnippetRepository;
import com.ingsis.snippets.tests.model.SnippetTest;
import com.ingsis.snippets.tests.model.TestStatus;
import com.ingsis.snippets.tests.repository.SnippetTestRepository;
import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.JWSHeader;
import com.nimbusds.jose.crypto.RSASSASigner;
import com.nimbusds.jose.jwk.JWKSet;
import com.nimbusds.jose.jwk.RSAKey;
import com.nimbusds.jose.jwk.gen.RSAKeyGenerator;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.SignedJWT;
import java.util.Date;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.SpringBootTest.WebEnvironment;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.core.annotation.Order;
import org.springframework.http.server.ServerHttpRequest;
import org.springframework.http.server.ServerHttpResponse;
import org.springframework.http.server.ServletServerHttpResponse;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configurers.AbstractHttpConfigurer;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.web.socket.CloseStatus;
import org.springframework.web.socket.TextMessage;
import org.springframework.web.socket.WebSocketHandler;
import org.springframework.web.socket.WebSocketSession;
import org.springframework.web.socket.client.standard.StandardWebSocketClient;
import org.springframework.web.socket.config.annotation.EnableWebSocket;
import org.springframework.web.socket.config.annotation.WebSocketConfigurer;
import org.springframework.web.socket.config.annotation.WebSocketHandlerRegistry;
import org.springframework.web.socket.handler.TextWebSocketHandler;
import org.springframework.web.socket.server.HandshakeInterceptor;

/**
 * The streaming test run (US 9) end to end over real WebSockets. Language Service is faked by a
 * handler at {@code /languages/{language}/run} in the same application.
 */
@SpringBootTest(webEnvironment = WebEnvironment.DEFINED_PORT, properties = "run.idle-timeout=2s")
@Import({TestcontainersConfiguration.class, TestRunRelayIntegrationTest.FakeLanguage.class})
class TestRunRelayIntegrationTest {

  private static final String ISSUER = "https://tenant.example.auth0.com/";
  private static final String AUDIENCE = "https://snippet-searcher/api";

  private static WireMockServer jwks;
  private static RSAKey signingKey;
  private static final List<String> LANGUAGE_SESSIONS = new CopyOnWriteArrayList<>();
  private static final List<String> LANGUAGE_RECEIVED = new CopyOnWriteArrayList<>();
  private static final Map<String, String> STARTS = new ConcurrentHashMap<>();

  private static final int PORT = freePort();

  @Autowired private SnippetRepository snippets;
  @Autowired private SnippetTestRepository tests;
  @MockitoBean private PermissionClient permissions;
  @MockitoBean private com.ingsis.snippets.clients.language.LanguageClient languageClient;

  private static int freePort() {
    try (java.net.ServerSocket socket = new java.net.ServerSocket(0)) {
      return socket.getLocalPort();
    } catch (java.io.IOException e) {
      throw new IllegalStateException(e);
    }
  }

  @BeforeAll
  static void startJwks() throws Exception {
    signingKey = new RSAKeyGenerator(2048).keyID("test-key").generate();
    jwks = new WireMockServer(WireMockConfiguration.options().dynamicPort());
    jwks.start();
    jwks.stubFor(
        com.github.tomakehurst.wiremock.client.WireMock.get(urlPathEqualTo("/jwks.json"))
            .willReturn(
                aResponse()
                    .withHeader("Content-Type", "application/json")
                    .withBody(new JWKSet(signingKey.toPublicJWK()).toString())));
  }

  @AfterAll
  static void stopJwks() {
    jwks.stop();
  }

  @DynamicPropertySource
  static void properties(DynamicPropertyRegistry registry) {
    registry.add("auth.issuer-uri", () -> ISSUER);
    registry.add("auth.audience", () -> AUDIENCE);
    registry.add("auth.jwks-uri", () -> "http://localhost:" + jwks.port() + "/jwks.json");
    registry.add("server.port", () -> PORT);
    registry.add("services.language.url", () -> "http://localhost:" + PORT);
  }

  @BeforeEach
  void reset() {
    LANGUAGE_SESSIONS.clear();
    LANGUAGE_RECEIVED.clear();
    STARTS.clear();
  }

  private UUID snippet(String language) {
    UUID id = UUID.randomUUID();
    snippets.save(new Snippet(id, "s", null, language, "1.1", "println(\"hi\");", "owner"));
    return id;
  }

  private UUID test(UUID snippetId, List<String> inputs, List<String> expected) {
    UUID id = UUID.randomUUID();
    tests.save(new SnippetTest(id, snippetId, "t", inputs, expected));
    return id;
  }

  private void allow(String user, UUID id) {
    when(permissions.check(user, id, PermissionAction.READ))
        .thenReturn(new PermissionCheck(true, PermissionRole.READ));
  }

  private String path(UUID snippetId, UUID testId, String user) {
    return "/snippets/" + snippetId + "/tests/" + testId + "/run?userId=" + user;
  }

  private Client connect(String pathAndQuery) throws Exception {
    Client client = new Client();
    client.session =
        new StandardWebSocketClient()
            .execute(client, "ws://localhost:" + PORT + pathAndQuery)
            .get(5, TimeUnit.SECONDS);
    return client;
  }

  private TestStatus status(UUID testId) {
    return tests.findById(testId).orElseThrow().getLastStatus();
  }

  @Test
  void streamsOutputThenAPassedResultAnswersInputsInOrderAndPersistsTheStatus() throws Exception {
    UUID id = snippet("echo");
    UUID testId = test(id, List.of("Ana"), List.of("hello", "hi Ana"));
    allow("user-ana", id);

    Client ui = connect(path(id, testId, "user-ana"));
    assertThat(ui.next()).contains("\"type\":\"output\"").contains("\"value\":\"hello\"");
    assertThat(ui.next()).contains("\"type\":\"output\"").contains("hi Ana");
    String result = ui.next();
    assertThat(result)
        .contains("\"type\":\"result\"")
        .contains("\"testId\":\"" + testId + "\"")
        .contains("\"status\":\"PASSED\"")
        .contains("\"expectedOutputs\":[\"hello\",\"hi Ana\"]")
        .contains("\"actualOutputs\":[\"hello\",\"hi Ana\"]")
        .contains("\"error\":null");
    assertThat(ui.closed.poll(5, TimeUnit.SECONDS).getCode()).isEqualTo(1000);

    assertThat(status(testId)).isEqualTo(TestStatus.PASSED);
    assertThat(STARTS.get("echo"))
        .contains("\"type\":\"start\"")
        .contains("\"version\":\"1.1\"")
        .contains("println(");
    assertThat(LANGUAGE_RECEIVED).anyMatch(m -> m.contains("\"value\":\"Ana\""));
  }

  @Test
  void theRestPostOnTheSamePathStillReturnsTheTestRunResult() {
    UUID id = snippet("echo");
    UUID testId = test(id, List.of("Ana"), List.of("hi Ana"));
    allow("user-ana", id);
    when(languageClient.test(
            org.mockito.ArgumentMatchers.any(),
            org.mockito.ArgumentMatchers.any(),
            org.mockito.ArgumentMatchers.any(),
            org.mockito.ArgumentMatchers.any(),
            org.mockito.ArgumentMatchers.any()))
        .thenReturn(
            new com.ingsis.snippets.clients.language.TestResult(
                true, List.of("hi Ana"), List.of("hi Ana"), null));

    String body =
        org.springframework.web.client.RestClient.create("http://localhost:" + PORT)
            .post()
            .uri("/snippets/{id}/tests/{testId}/run", id, testId)
            .header("X-User-Id", "user-ana")
            .retrieve()
            .body(String.class);

    assertThat(body).contains("\"status\":\"PASSED\"").contains(testId.toString());
    assertThat(status(testId)).isEqualTo(TestStatus.PASSED);
  }

  @Test
  void differentOutputsFinishFailedWithTheActualOutputs() throws Exception {
    UUID id = snippet("echo");
    UUID testId = test(id, List.of("Ana"), List.of("hello", "bye Ana"));
    allow("user-ana", id);

    Client ui = connect(path(id, testId, "user-ana"));
    ui.next();
    ui.next();
    assertThat(ui.next())
        .contains("\"status\":\"FAILED\"")
        .contains("\"actualOutputs\":[\"hello\",\"hi Ana\"]")
        .contains("\"error\":null");
    assertThat(ui.closed.poll(5, TimeUnit.SECONDS).getCode()).isEqualTo(1000);
    assertThat(status(testId)).isEqualTo(TestStatus.FAILED);
  }

  @Test
  void runningOutOfInputsStopsTheExecutionAndFailsTheTest() throws Exception {
    UUID id = snippet("ask2");
    UUID testId = test(id, List.of("only-one"), List.of("got:only-one", "got:more"));
    allow("user-ana", id);

    Client ui = connect(path(id, testId, "user-ana"));
    assertThat(ui.next()).contains("got:only-one");
    String result = ui.next();
    assertThat(result)
        .contains("\"type\":\"result\"")
        .contains("\"status\":\"FAILED\"")
        .contains("El test no tiene suficientes inputs");
    assertThat(ui.closed.poll(5, TimeUnit.SECONDS).getCode()).isEqualTo(1000);
    assertThat(status(testId)).isEqualTo(TestStatus.FAILED);
    for (int i = 0;
        i < 30 && LANGUAGE_RECEIVED.stream().noneMatch(m -> m.contains("\"stop\""));
        i++) {
      Thread.sleep(100);
    }
    assertThat(LANGUAGE_RECEIVED).anyMatch(m -> m.contains("\"type\":\"stop\""));
  }

  @Test
  void aProgramErrorFinishesFailedWithTheErrorShape() throws Exception {
    UUID id = snippet("failing");
    UUID testId = test(id, List.of(), List.of("x"));
    allow("user-ana", id);

    Client ui = connect(path(id, testId, "user-ana"));
    assertThat(ui.next()).contains("\"type\":\"output\"");
    assertThat(ui.next())
        .contains("\"type\":\"result\"")
        .contains("\"status\":\"FAILED\"")
        .contains("\"rule\":\"runtime\"")
        .contains("\"message\":\"boom\"")
        .contains("\"line\":3")
        .contains("\"column\":4");
    assertThat(ui.closed.poll(5, TimeUnit.SECONDS).getCode()).isEqualTo(1000);
    assertThat(status(testId)).isEqualTo(TestStatus.FAILED);
  }

  @Test
  void validJwtInTheQueryIdentifiesTheUser() throws Exception {
    UUID id = snippet("echo");
    UUID testId = test(id, List.of("Ana"), List.of("hello", "hi Ana"));
    allow("auth0|usr_1", id);

    Client ui =
        connect(
            "/snippets/" + id + "/tests/" + testId + "/run?access_token=" + token("auth0|usr_1"));
    ui.next();
    ui.next();
    assertThat(ui.next()).contains("\"status\":\"PASSED\"");
    verify(permissions).check("auth0|usr_1", id, PermissionAction.READ);
  }

  @Test
  void invalidTokenOrMissingIdentityRejectsTheHandshake() {
    UUID id = UUID.randomUUID();
    assertThatThrownBy(
            () -> connect("/snippets/" + id + "/tests/" + id + "/run?access_token=garbage"))
        .hasMessageContaining("401");
    assertThatThrownBy(() -> connect("/snippets/" + id + "/tests/" + id + "/run"))
        .hasMessageContaining("401");
  }

  @Test
  void withoutReadPermissionAnErrorIsSentAndLanguageIsNeverContacted() throws Exception {
    UUID id = snippet("echo");
    UUID testId = test(id, List.of("Ana"), List.of("x"));
    when(permissions.check("user-bob", id, PermissionAction.READ))
        .thenReturn(new PermissionCheck(false, null));

    Client ui = connect(path(id, testId, "user-bob"));
    assertThat(ui.next()).contains("\"type\":\"error\"");
    assertThat(ui.closed.poll(5, TimeUnit.SECONDS).getCode()).isEqualTo(1008);
    assertThat(LANGUAGE_SESSIONS).isEmpty();
    assertThat(status(testId)).isEqualTo(TestStatus.NOT_RUN);
  }

  @Test
  void unknownSnippetUnknownTestOrATestOfAnotherSnippetIsAnError() throws Exception {
    UUID id = snippet("echo");
    UUID other = snippet("echo");
    UUID foreignTest = test(other, List.of(), List.of());
    allow("user-ana", id);
    UUID missing = UUID.randomUUID();
    allow("user-ana", missing);

    for (String p :
        List.of(
            path(id, UUID.randomUUID(), "user-ana"),
            path(id, foreignTest, "user-ana"),
            path(missing, foreignTest, "user-ana"))) {
      Client ui = connect(p);
      assertThat(ui.next()).contains("\"type\":\"error\"").contains("not found");
      assertThat(ui.closed.poll(5, TimeUnit.SECONDS).getCode()).isEqualTo(1008);
    }
    Client malformed = connect("/snippets/not-a-uuid/tests/also-not/run?userId=user-ana");
    assertThat(malformed.next()).contains("\"type\":\"error\"");
    assertThat(malformed.closed.poll(5, TimeUnit.SECONDS).getCode()).isEqualTo(1008);
    assertThat(LANGUAGE_SESSIONS).isEmpty();
  }

  @Test
  void unreachableLanguageSendsAnErrorThenCloses1011() throws Exception {
    UUID id = snippet("down");
    UUID testId = test(id, List.of(), List.of());
    allow("user-ana", id);

    Client ui = connect(path(id, testId, "user-ana"));
    assertThat(ui.next()).contains("\"type\":\"error\"");
    assertThat(ui.closed.poll(5, TimeUnit.SECONDS).getCode()).isEqualTo(1011);
    assertThat(status(testId)).isEqualTo(TestStatus.NOT_RUN);
  }

  @Test
  void languageDroppingTheConnectionIsAnInfrastructureError() throws Exception {
    UUID id = snippet("crash");
    UUID testId = test(id, List.of(), List.of());
    allow("user-ana", id);

    Client ui = connect(path(id, testId, "user-ana"));
    assertThat(ui.next()).contains("\"type\":\"error\"");
    assertThat(ui.closed.poll(5, TimeUnit.SECONDS).getCode()).isEqualTo(1011);
  }

  @Test
  void stopAbortsWithoutAResultOrAStatusChange() throws Exception {
    UUID id = snippet("silent");
    UUID testId = test(id, List.of(), List.of());
    allow("user-ana", id);

    Client ui = connect(path(id, testId, "user-ana"));
    for (int i = 0; i < 50 && LANGUAGE_SESSIONS.isEmpty(); i++) {
      Thread.sleep(100);
    }
    ui.send("{\"type\":\"stop\"}");
    assertThat(ui.closed.poll(5, TimeUnit.SECONDS).getCode()).isEqualTo(1000);
    assertThat(ui.messages).isEmpty();
    assertThat(status(testId)).isEqualTo(TestStatus.NOT_RUN);
  }

  @Test
  void aSilentLanguageTimesOutWithAnError() throws Exception {
    UUID id = snippet("silent");
    UUID testId = test(id, List.of(), List.of());
    allow("user-ana", id);

    Client ui = connect(path(id, testId, "user-ana"));
    assertThat(ui.next()).contains("\"type\":\"error\"");
    assertThat(ui.closed.poll(5, TimeUnit.SECONDS).getCode()).isEqualTo(1011);
  }

  private static String token(String subject) throws Exception {
    Date now = new Date();
    JWTClaimsSet claims =
        new JWTClaimsSet.Builder()
            .subject(subject)
            .issuer(ISSUER)
            .audience(AUDIENCE)
            .issueTime(new Date(now.getTime() - 3_600_000))
            .expirationTime(new Date(now.getTime() + 600_000))
            .build();
    SignedJWT jwt =
        new SignedJWT(
            new JWSHeader.Builder(JWSAlgorithm.RS256).keyID(signingKey.getKeyID()).build(), claims);
    jwt.sign(new RSASSASigner(signingKey));
    return jwt.serialize();
  }

  /** The UI side: collects what the handler sends. */
  private static final class Client extends TextWebSocketHandler {
    final BlockingQueue<String> messages = new LinkedBlockingQueue<>();
    final BlockingQueue<CloseStatus> closed = new LinkedBlockingQueue<>();
    WebSocketSession session;

    String next() throws InterruptedException {
      String message = messages.poll(5, TimeUnit.SECONDS);
      assertThat(message).as("a message from the handler").isNotNull();
      return message;
    }

    void send(String json) throws Exception {
      session.sendMessage(new TextMessage(json));
    }

    @Override
    protected void handleTextMessage(WebSocketSession s, TextMessage message) {
      messages.add(message.getPayload());
    }

    @Override
    public void afterConnectionClosed(WebSocketSession s, CloseStatus status) {
      closed.add(status);
    }
  }

  /** Test-only Language Service: a scripted {@code /languages/{language}/run}. */
  @TestConfiguration(proxyBeanMethods = false)
  @EnableWebSocket
  static class FakeLanguage implements WebSocketConfigurer {

    @Bean
    @Order(0)
    SecurityFilterChain fakeLanguageChain(HttpSecurity http) throws Exception {
      return http.securityMatcher("/languages/*/run")
          .csrf(AbstractHttpConfigurer::disable)
          .authorizeHttpRequests(a -> a.anyRequest().permitAll())
          .build();
    }

    @Override
    public void registerWebSocketHandlers(WebSocketHandlerRegistry registry) {
      registry
          .addHandler(new Script(), "/languages/{language}/run")
          .addInterceptors(new Refuse())
          .setAllowedOrigins("*");
    }

    private static String languageOf(WebSocketSession s) {
      return s.getUri().getPath().split("/")[2];
    }

    /** The language "down" refuses the handshake: Language is unreachable. */
    static final class Refuse implements HandshakeInterceptor {
      @Override
      public boolean beforeHandshake(
          ServerHttpRequest request,
          ServerHttpResponse response,
          WebSocketHandler handler,
          Map<String, Object> attributes) {
        if (request.getURI().getPath().contains("/down/")) {
          ((ServletServerHttpResponse) response).getServletResponse().setStatus(503);
          return false;
        }
        return true;
      }

      @Override
      public void afterHandshake(
          ServerHttpRequest request,
          ServerHttpResponse response,
          WebSocketHandler handler,
          Exception exception) {}
    }

    static final class Script extends TextWebSocketHandler {

      @Override
      public void afterConnectionEstablished(WebSocketSession session) {
        LANGUAGE_SESSIONS.add(session.getId());
      }

      private static void send(WebSocketSession s, String json) throws Exception {
        s.sendMessage(new TextMessage(json));
      }

      @Override
      protected void handleTextMessage(WebSocketSession session, TextMessage message)
          throws Exception {
        String payload = message.getPayload();
        LANGUAGE_RECEIVED.add(payload);
        String language = languageOf(session);
        if (payload.contains("\"type\":\"start\"")) {
          STARTS.put(language, payload);
          switch (language) {
            case "echo" -> {
              send(session, "{\"type\":\"output\",\"value\":\"hello\"}");
              send(session, "{\"type\":\"input-request\",\"prompt\":\"name?\"}");
            }
            case "ask2" -> send(session, "{\"type\":\"input-request\",\"prompt\":\"?\"}");
            case "failing" -> {
              send(session, "{\"type\":\"output\",\"value\":\"x\"}");
              send(session, "{\"type\":\"error\",\"message\":\"boom\",\"line\":3,\"column\":4}");
              session.close(CloseStatus.NORMAL);
            }
            case "crash" -> session.close(new CloseStatus(1011, "boom"));
            default -> {
              // "silent" waits for the other side.
            }
          }
        } else if (payload.contains("\"type\":\"input\"")) {
          String value = payload.replaceAll(".*\"value\":\"([^\"]*)\".*", "$1");
          if (language.equals("echo")) {
            send(session, "{\"type\":\"output\",\"value\":\"hi " + value + "\"}");
            send(session, "{\"type\":\"finished\"}");
            session.close(CloseStatus.NORMAL);
          } else {
            send(session, "{\"type\":\"output\",\"value\":\"got:" + value + "\"}");
            send(session, "{\"type\":\"input-request\",\"prompt\":\"?\"}");
          }
        } else if (payload.contains("\"type\":\"stop\"")) {
          session.close(CloseStatus.NORMAL);
        }
      }
    }
  }
}
