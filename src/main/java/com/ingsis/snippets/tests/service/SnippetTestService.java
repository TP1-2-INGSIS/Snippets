package com.ingsis.snippets.tests.service;

import com.ingsis.snippets.authorization.AuthorizationService;
import com.ingsis.snippets.clients.language.LanguageClient;
import com.ingsis.snippets.clients.language.TestResult;
import com.ingsis.snippets.clients.permission.PermissionAction;
import com.ingsis.snippets.common.error.NotFoundException;
import com.ingsis.snippets.common.identity.CurrentUser;
import com.ingsis.snippets.common.logging.LogContext;
import com.ingsis.snippets.snippet.model.Snippet;
import com.ingsis.snippets.snippet.repository.SnippetRepository;
import com.ingsis.snippets.snippet.storage.SnippetStorage;
import com.ingsis.snippets.tasks.TaskEvent;
import com.ingsis.snippets.tasks.TaskPublisher;
import com.ingsis.snippets.tasks.TasksProperties;
import com.ingsis.snippets.tests.dto.TestRequest;
import com.ingsis.snippets.tests.dto.TestRunResult;
import com.ingsis.snippets.tests.dto.TestView;
import com.ingsis.snippets.tests.model.SnippetTest;
import com.ingsis.snippets.tests.model.TestStatus;
import com.ingsis.snippets.tests.repository.SnippetTestRepository;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * CRUD y ejecución de tests por snippet (US 8, 9). El assert lo hace Language Service: este
 * servicio solo traduce {@code passed} a {@code PASSED}/{@code FAILED} (D12).
 */
@Service
public class SnippetTestService {

  private static final Logger log = LoggerFactory.getLogger(SnippetTestService.class);

  private final SnippetTestRepository tests;

  private final SnippetRepository snippets;

  private final AuthorizationService authorization;

  private final LanguageClient language;

  private final SnippetStorage storage;

  private final TaskPublisher publisher;

  private final TasksProperties properties;

  public SnippetTestService(
      SnippetTestRepository tests,
      SnippetRepository snippets,
      AuthorizationService authorization,
      LanguageClient language,
      SnippetStorage storage,
      TaskPublisher publisher,
      TasksProperties properties) {
    this.tests = tests;
    this.snippets = snippets;
    this.authorization = authorization;
    this.language = language;
    this.storage = storage;
    this.publisher = publisher;
    this.properties = properties;
  }

  @Transactional
  public TestView create(CurrentUser user, UUID snippetId, TestRequest request) {
    authorization.require(user, snippetId, PermissionAction.WRITE);
    requireSnippet(snippetId);
    SnippetTest test =
        new SnippetTest(
            UUID.randomUUID(),
            snippetId,
            request.name(),
            request.inputs(),
            request.expectedOutputs());
    return TestView.of(tests.save(test));
  }

  @Transactional(readOnly = true)
  public List<TestView> list(CurrentUser user, UUID snippetId) {
    authorization.require(user, snippetId, PermissionAction.READ);
    return tests.findBySnippetId(snippetId).stream().map(TestView::of).toList();
  }

  @Transactional
  public TestView update(CurrentUser user, UUID snippetId, UUID testId, TestRequest request) {
    authorization.require(user, snippetId, PermissionAction.WRITE);
    SnippetTest test = requireTest(snippetId, testId);
    test.setName(request.name());
    test.setInputs(request.inputs());
    test.setExpectedOutputs(request.expectedOutputs());
    return TestView.of(tests.save(test));
  }

  @Transactional
  public void delete(CurrentUser user, UUID snippetId, UUID testId) {
    authorization.require(user, snippetId, PermissionAction.WRITE);
    SnippetTest test = requireTest(snippetId, testId);
    tests.delete(test);
  }

  @Transactional
  public TestRunResult run(CurrentUser user, UUID snippetId, UUID testId) {
    authorization.require(user, snippetId, PermissionAction.READ);
    Snippet snippet = requireSnippet(snippetId);
    SnippetTest test = requireTest(snippetId, testId);

    TestResult result =
        language.test(
            snippet.getLanguage(),
            storage.get(snippetId),
            snippet.getVersion(),
            test.getInputs(),
            test.getExpectedOutputs());
    TestStatus status = result.passed() ? TestStatus.PASSED : TestStatus.FAILED;
    test.recordRun(status, result.error() == null ? null : result.error().message());
    tests.save(test);
    LogContext.logTestFinished(log, snippetId, testId, result.passed());
    return new TestRunResult(
        testId, status, result.expectedOutputs(), result.actualOutputs(), result.error());
  }

  /** Guarda el resultado de una corrida manual por WebSocket (US 9), en su propia transacción. */
  @Transactional
  public void recordRun(UUID testId, TestStatus status) {
    tests
        .findById(testId)
        .ifPresent(test -> {
          test.recordRun(status);
          tests.save(test);
          LogContext.logTestFinished(
              log, test.getSnippetId(), test.getId(), status == TestStatus.PASSED);
        });
  }

  /**
   * Marca PENDING todos los tests del snippet y encola una tarea TEST por cada uno (US 16, D13).
   * Corre dentro de la transacción del update: las tareas se publican después del commit. Si no se
   * puede leer el contenido o armar una tarea, ese test queda FAILED y los demás siguen.
   *
   * @return cuántas tareas se encolaron
   */
  @Transactional
  public int enqueueAll(UUID snippetId) {
    Snippet snippet = snippets.findById(snippetId).orElse(null);
    List<SnippetTest> all = tests.findBySnippetId(snippetId);
    if (snippet == null || all.isEmpty()) {
      return 0;
    }
    return enqueue(snippet, all, 0);
  }

  /**
   * Reaper: re-encola los tests PENDING hace más de {@code tasks.timeout}, hasta {@code
   * tasks.max-requeues} veces; después quedan FAILED, así ninguno queda PENDING para siempre.
   *
   * @return cuántas tareas se re-encolaron
   */
  @Transactional
  public int requeueStalled(Instant now) {
    List<SnippetTest> stalled =
        tests.findStalled(TestStatus.PENDING, now.minus(properties.timeout()));
    Map<UUID, List<SnippetTest>> bySnippet = new LinkedHashMap<>();
    for (SnippetTest test : stalled) {
      if (test.getAttempts() >= properties.maxRequeues()) {
        log.warn("Giving up on test {} after {} requeues", test.getId(), test.getAttempts());
        test.recordRun(TestStatus.FAILED);
      } else {
        bySnippet.computeIfAbsent(test.getSnippetId(), k -> new ArrayList<>()).add(test);
      }
    }
    int queued = 0;
    for (Map.Entry<UUID, List<SnippetTest>> entry : bySnippet.entrySet()) {
      Snippet snippet = snippets.findById(entry.getKey()).orElse(null);
      if (snippet == null) {
        continue;
      }
      for (SnippetTest test : entry.getValue()) {
        queued += enqueue(snippet, List.of(test), test.getAttempts() + 1);
      }
    }
    return queued;
  }

  private int enqueue(Snippet snippet, List<SnippetTest> toRun, int attempts) {
    String content;
    try {
      content = storage.get(snippet.getId());
    } catch (RuntimeException ex) {
      log.warn("Auto-run skipped for snippet {}: could not load its content", snippet.getId(), ex);
      toRun.forEach(t -> t.recordRun(TestStatus.FAILED));
      return 0;
    }
    Instant now = Instant.now();
    List<TaskEvent> events = new ArrayList<>();
    for (SnippetTest test : toRun) {
      try {
        TaskEvent event = TaskEvent.forTest(snippet, content, test);
        test.markPending(now, attempts, event.taskId());
        events.add(event);
      } catch (RuntimeException ex) {
        log.warn("Could not enqueue test {} of snippet {}", test.getId(), snippet.getId(), ex);
        test.recordRun(TestStatus.FAILED);
      }
    }
    publisher.publishAfterCommit(events);
    return events.size();
  }

  private Snippet requireSnippet(UUID snippetId) {
    return snippets
        .findById(snippetId)
        .orElseThrow(() -> new NotFoundException("Snippet " + snippetId + " not found"));
  }

  private SnippetTest requireTest(UUID snippetId, UUID testId) {
    return tests
        .findByIdAndSnippetId(testId, snippetId)
        .orElseThrow(() -> new NotFoundException("Test " + testId + " not found"));
  }
}
