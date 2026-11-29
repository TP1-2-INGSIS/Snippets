package com.ingsis.snippets.run;

import com.ingsis.snippets.clients.ServicesProperties;
import com.ingsis.snippets.clients.language.SourceError;
import com.ingsis.snippets.clients.permission.PermissionAction;
import com.ingsis.snippets.clients.permission.PermissionCheck;
import com.ingsis.snippets.clients.permission.PermissionClient;
import com.ingsis.snippets.common.requestid.RequestId;
import com.ingsis.snippets.snippet.model.Snippet;
import com.ingsis.snippets.snippet.repository.SnippetRepository;
import com.ingsis.snippets.snippet.storage.SnippetStorage;
import com.ingsis.snippets.tests.model.SnippetTest;
import com.ingsis.snippets.tests.model.TestStatus;
import com.ingsis.snippets.tests.repository.SnippetTestRepository;
import com.ingsis.snippets.tests.service.SnippetTestService;
import jakarta.annotation.PreDestroy;
import jakarta.websocket.ContainerProvider;
import jakarta.websocket.WebSocketContainer;
import java.io.IOException;
import java.net.URI;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.socket.CloseStatus;
import org.springframework.web.socket.TextMessage;
import org.springframework.web.socket.WebSocketHttpHeaders;
import org.springframework.web.socket.WebSocketSession;
import org.springframework.web.socket.client.standard.StandardWebSocketClient;
import org.springframework.web.socket.handler.ConcurrentWebSocketSessionDecorator;
import org.springframework.web.socket.handler.TextWebSocketHandler;
import org.springframework.web.util.UriComponentsBuilder;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/**
 * Corre un test mientras se evalúa y transmite la salida en vivo (US 9). Snippets autentica y
 * autoriza (READ sobre el snippet, el test debe pertenecerle), abre la sesión interactiva con
 * Language, le manda {@code start} y contesta cada {@code input-request} con el siguiente input del
 * test. Hacia la UI:
 *
 * <ul>
 *   <li>{@code {"type":"output","value":...}} por cada salida de Language, apenas ocurre.
 *   <li>{@code {"type":"result",...}} al terminar (mismo criterio y forma que el run REST), y se
 *       cierra con 1000. Se persiste {@code lastStatus}.
 *   <li>{@code {"type":"error","message":...}} ante problemas de infraestructura, y se cierra.
 * </ul>
 *
 * La UI puede mandar {@code {"type":"stop"}} para abortar: se corta la ejecución y se cierra con
 * 1000 sin resultado ni cambio de estado.
 */
@Component
class TestRunHandler extends TextWebSocketHandler {

  static final String NOT_ENOUGH_INPUTS = "El test no tiene suficientes inputs";

  private static final Logger LOG = LoggerFactory.getLogger(TestRunHandler.class);
  private static final int SEND_TIME_LIMIT_MS = 10_000;
  private static final int SEND_BUFFER_LIMIT_BYTES = 4 * 1024 * 1024;
  private static final long CONNECT_TIMEOUT_SECONDS = 5;

  private final PermissionClient permissions;
  private final SnippetRepository snippets;
  private final SnippetTestRepository tests;
  private final SnippetTestService testService;
  private final SnippetStorage storage;
  private final ServicesProperties services;
  private final RunProperties properties;
  private final ObjectMapper objectMapper;
  private final StandardWebSocketClient client;
  private final ScheduledExecutorService scheduler =
      Executors.newSingleThreadScheduledExecutor(r -> {
        Thread t = new Thread(r, "test-run-idle");
        t.setDaemon(true);
        return t;
      });
  private final Map<String, Execution> executions = new ConcurrentHashMap<>();

  TestRunHandler(
      PermissionClient permissions,
      SnippetRepository snippets,
      SnippetTestRepository tests,
      SnippetTestService testService,
      SnippetStorage storage,
      ServicesProperties services,
      RunProperties properties,
      ObjectMapper objectMapper) {
    this.permissions = permissions;
    this.snippets = snippets;
    this.tests = tests;
    this.testService = testService;
    this.storage = storage;
    this.services = services;
    this.properties = properties;
    this.objectMapper = objectMapper;
    WebSocketContainer container = ContainerProvider.getWebSocketContainer();
    container.setDefaultMaxTextMessageBufferSize(RunHandler.MAX_MESSAGE_BYTES);
    this.client = new StandardWebSocketClient(container);
  }

  @PreDestroy
  void shutdown() {
    scheduler.shutdownNow();
  }

  @Override
  public void afterConnectionEstablished(WebSocketSession raw) {
    WebSocketSession ui =
        new ConcurrentWebSocketSessionDecorator(raw, SEND_TIME_LIMIT_MS, SEND_BUFFER_LIMIT_BYTES);
    Execution execution = new Execution(ui);
    executions.put(raw.getId(), execution);

    Object user = raw.getAttributes().get(RunWebSocketConfig.ATTR_USER);
    Object snippetId = raw.getAttributes().get(RunWebSocketConfig.ATTR_SNIPPET);
    Object testId = raw.getAttributes().get(RunWebSocketConfig.ATTR_TEST);
    if (!(user instanceof String userId)
        || !(snippetId instanceof UUID sid)
        || !(testId instanceof UUID tid)) {
      execution.fail("Unauthorized", CloseStatus.POLICY_VIOLATION);
      return;
    }
    try {
      PermissionCheck check = permissions.check(userId, sid, PermissionAction.READ);
      if (!check.allowed() || check.role() == null) {
        execution.fail("Forbidden", CloseStatus.POLICY_VIOLATION);
        return;
      }
      Optional<Snippet> snippet = snippets.findById(sid);
      if (snippet.isEmpty()) {
        execution.fail("Snippet " + sid + " not found", CloseStatus.POLICY_VIOLATION);
        return;
      }
      Optional<SnippetTest> test = tests.findByIdAndSnippetId(tid, sid);
      if (test.isEmpty()) {
        execution.fail("Test " + tid + " not found", CloseStatus.POLICY_VIOLATION);
        return;
      }
      execution.begin(test.get());
      connectToLanguage(execution, snippet.get(), storage.get(sid), requestId(raw));
    } catch (RuntimeException e) {
      LOG.warn("Test run for snippet {} failed: {}", sid, e.toString());
      execution.fail("Execution service unavailable", CloseStatus.SERVER_ERROR);
    }
  }

  private static String requestId(WebSocketSession raw) {
    Object id = raw.getAttributes().get(RunWebSocketConfig.ATTR_REQUEST_ID);
    return id instanceof String s ? s : null;
  }

  private void connectToLanguage(
      Execution execution, Snippet snippet, String content, String requestId) {
    WebSocketHttpHeaders headers = new WebSocketHttpHeaders();
    if (requestId != null) {
      headers.add(RequestId.HEADER, requestId);
    }
    URI uri = languageUri(snippet.getLanguage());
    WebSocketSession lang;
    try {
      lang =
          client
              .execute(new LanguageHandler(execution), headers, uri)
              .get(CONNECT_TIMEOUT_SECONDS, TimeUnit.SECONDS);
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      throw new IllegalStateException("Interrupted while connecting to Language", e);
    } catch (Exception e) {
      throw new IllegalStateException("Language service unreachable", e);
    }
    execution.attach(
        new ConcurrentWebSocketSessionDecorator(lang, SEND_TIME_LIMIT_MS, SEND_BUFFER_LIMIT_BYTES));
    execution.sendToLanguage(
        objectMapper.writeValueAsString(
            Map.of(
                "type",
                "start",
                "content",
                content,
                "version",
                snippet.getVersion(),
                "env",
                Map.of())));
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

  @Override
  protected void handleTextMessage(WebSocketSession session, TextMessage message) {
    Execution execution = executions.get(session.getId());
    if (execution == null) {
      return;
    }
    try {
      if ("stop".equals(objectMapper.readTree(message.getPayload()).path("type").asString(""))) {
        execution.abort();
      }
    } catch (RuntimeException e) {
      LOG.debug("Ignoring a malformed message from the UI");
    }
  }

  @Override
  public void handleTransportError(WebSocketSession session, Throwable exception) {
    Execution execution = executions.get(session.getId());
    if (execution != null) {
      execution.abort();
    }
  }

  @Override
  public void afterConnectionClosed(WebSocketSession session, CloseStatus status) {
    Execution execution = executions.remove(session.getId());
    if (execution != null) {
      execution.abort();
    }
  }

  /** One test run: the UI session, the Language session and what was seen so far. */
  private final class Execution {

    private final WebSocketSession ui;
    private final AtomicBoolean done = new AtomicBoolean();
    private final List<String> actual = new ArrayList<>();
    private volatile @Nullable WebSocketSession language;
    private volatile @Nullable ScheduledFuture<?> idle;
    private volatile @Nullable SnippetTest test;
    private @Nullable SourceError pendingError;
    private int nextInput;

    Execution(WebSocketSession ui) {
      this.ui = ui;
      touch();
    }

    void begin(SnippetTest test) {
      this.test = test;
    }

    void attach(WebSocketSession language) {
      this.language = language;
      // The run may have ended while connecting: don't leak the new session.
      if (done.get()) {
        closeQuietly(language, CloseStatus.NORMAL);
      }
    }

    synchronized void touch() {
      ScheduledFuture<?> previous = idle;
      if (previous != null) {
        previous.cancel(false);
      }
      if (!done.get()) {
        idle =
            scheduler.schedule(
                () -> fail("Execution timed out", CloseStatus.SERVER_ERROR),
                properties.idleTimeout().toMillis(),
                TimeUnit.MILLISECONDS);
      }
    }

    void sendToLanguage(String json) {
      touch();
      WebSocketSession target = language;
      if (target == null || !target.isOpen()) {
        return;
      }
      try {
        target.sendMessage(new TextMessage(json));
      } catch (IOException | RuntimeException e) {
        fail("Execution service unavailable", CloseStatus.SERVER_ERROR);
      }
    }

    /** One JSON message from Language. */
    synchronized void onLanguageMessage(String payload) {
      if (done.get()) {
        return;
      }
      touch();
      JsonNode node;
      try {
        node = objectMapper.readTree(payload);
      } catch (RuntimeException e) {
        fail("Invalid message from the execution service", CloseStatus.SERVER_ERROR);
        return;
      }
      switch (node.path("type").asString("")) {
        case "output" -> {
          String value = node.path("value").asString("");
          actual.add(value);
          sendToUi(Map.of("type", "output", "value", value));
        }
        case "input-request" -> answerInput();
        case "finished" -> complete(null);
        case "error" ->
            // Language closes right after; the close code tells a program error from a failure.
            pendingError =
                new SourceError(
                    "runtime",
                    node.path("message").asString(""),
                    node.path("line").asInt(0),
                    node.path("column").asInt(0));
        default -> LOG.debug("Ignoring a Language message of an unknown type");
      }
    }

    private void answerInput() {
      SnippetTest current = test;
      List<String> inputs = current == null ? List.of() : current.getInputs();
      if (nextInput < inputs.size()) {
        sendToLanguage(
            objectMapper.writeValueAsString(
                Map.of("type", "input", "value", inputs.get(nextInput++))));
        return;
      }
      sendToLanguage("{\"type\":\"stop\"}");
      complete(new SourceError("inputs", NOT_ENOUGH_INPUTS, 0, 0));
    }

    /** Language closed its side: a program error ends the run; anything else is a failure. */
    synchronized void onLanguageClosed(CloseStatus status) {
      if (done.get()) {
        return;
      }
      SourceError error = pendingError;
      if (error != null && status.getCode() == CloseStatus.NORMAL.getCode()) {
        complete(error);
      } else {
        fail(
            error != null ? error.message() : "Execution service closed the connection",
            CloseStatus.SERVER_ERROR);
      }
    }

    /** Persists the status, sends the final {@code result} and closes normally. */
    private void complete(@Nullable SourceError error) {
      if (!done.compareAndSet(false, true)) {
        return;
      }
      SnippetTest current = test;
      List<String> expected = current == null ? List.of() : current.getExpectedOutputs();
      List<String> outputs = List.copyOf(actual);
      TestStatus status =
          error == null && outputs.equals(expected) ? TestStatus.PASSED : TestStatus.FAILED;
      if (current != null) {
        try {
          testService.recordRun(current.getId(), status);
        } catch (RuntimeException e) {
          LOG.warn("Could not persist the status of test {}: {}", current.getId(), e.toString());
        }
      }
      Map<String, Object> result = new LinkedHashMap<>();
      result.put("type", "result");
      result.put("testId", current == null ? null : current.getId());
      result.put("status", status);
      result.put("expectedOutputs", expected);
      result.put("actualOutputs", outputs);
      result.put("error", error);
      sendToUi(result);
      finish(CloseStatus.NORMAL);
    }

    /** Tells the UI what went wrong with an {@code error} message, then closes. */
    void fail(String message, CloseStatus status) {
      if (!done.compareAndSet(false, true)) {
        return;
      }
      sendToUi(Map.of("type", "error", "message", message));
      finish(status);
    }

    /** Stops the run without a result: the UI sent {@code stop} or went away. */
    void abort() {
      if (!done.compareAndSet(false, true)) {
        return;
      }
      WebSocketSession target = language;
      if (target != null && target.isOpen()) {
        try {
          target.sendMessage(new TextMessage("{\"type\":\"stop\"}"));
        } catch (IOException | RuntimeException e) {
          LOG.debug("Could not forward stop: {}", e.toString());
        }
      }
      finish(CloseStatus.NORMAL);
    }

    private void sendToUi(Object payload) {
      if (!ui.isOpen()) {
        return;
      }
      try {
        ui.sendMessage(new TextMessage(objectMapper.writeValueAsString(payload)));
      } catch (IOException | RuntimeException e) {
        LOG.debug("Could not deliver a message to the UI: {}", e.toString());
      }
    }

    private void finish(CloseStatus status) {
      ScheduledFuture<?> pending = idle;
      if (pending != null) {
        pending.cancel(false);
      }
      executions.values().remove(this);
      closeQuietly(language, CloseStatus.NORMAL);
      closeQuietly(ui, status);
    }

    private void closeQuietly(@Nullable WebSocketSession session, CloseStatus status) {
      if (session == null) {
        return;
      }
      try {
        session.close(status);
      } catch (IOException | RuntimeException e) {
        LOG.debug("Close failed: {}", e.toString());
      }
    }
  }

  /** The client side of the Language connection. */
  private final class LanguageHandler extends TextWebSocketHandler {

    private final Execution execution;

    LanguageHandler(Execution execution) {
      this.execution = execution;
    }

    @Override
    protected void handleTextMessage(WebSocketSession session, TextMessage message) {
      execution.onLanguageMessage(message.getPayload());
    }

    @Override
    public void handleTransportError(WebSocketSession session, Throwable exception) {
      execution.fail("Execution service unavailable", CloseStatus.SERVER_ERROR);
    }

    @Override
    public void afterConnectionClosed(WebSocketSession session, CloseStatus status) {
      execution.onLanguageClosed(status);
    }
  }
}
