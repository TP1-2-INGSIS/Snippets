package com.ingsis.snippets.common.logging;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.ingsis.snippets.authorization.AuthorizationService;
import com.ingsis.snippets.clients.language.LanguageClient;
import com.ingsis.snippets.clients.language.ValidationResult;
import com.ingsis.snippets.clients.permission.PermissionAction;
import com.ingsis.snippets.clients.permission.PermissionClient;
import com.ingsis.snippets.clients.permission.PermissionRole;
import com.ingsis.snippets.clients.permission.SnippetPermission;
import com.ingsis.snippets.common.identity.CurrentUser;
import com.ingsis.snippets.common.requestid.RequestId;
import com.ingsis.snippets.rules.dto.RuleConfigResponse;
import com.ingsis.snippets.rules.model.RuleKind;
import com.ingsis.snippets.rules.service.RulesService;
import com.ingsis.snippets.sharing.service.SharingService;
import com.ingsis.snippets.snippet.dto.UpdateSnippetRequest;
import com.ingsis.snippets.snippet.model.Snippet;
import com.ingsis.snippets.snippet.repository.SnippetRepository;
import com.ingsis.snippets.snippet.service.RuleApplier;
import com.ingsis.snippets.snippet.service.SnippetService;
import com.ingsis.snippets.snippet.storage.SnippetStorage;
import com.ingsis.snippets.tasks.ContentHash;
import com.ingsis.snippets.tasks.ResultProcessor;
import com.ingsis.snippets.tasks.ResultStatus;
import com.ingsis.snippets.tasks.TaskEvent;
import com.ingsis.snippets.tasks.TaskPublisher;
import com.ingsis.snippets.tasks.TaskResultEvent;
import com.ingsis.snippets.tasks.TaskType;
import com.ingsis.snippets.tasks.TasksProperties;
import com.ingsis.snippets.tests.model.SnippetTest;
import com.ingsis.snippets.tests.repository.SnippetTestRepository;
import java.time.Instant;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.AuthorityUtils;
import org.springframework.security.core.context.SecurityContextHolder;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/** Business events: message format, MDC ids, and that no content ever reaches the logs. */
class BusinessLogEventsTest {

  private static final String SECRET = "println(\"TOP-SECRET-CONTENT\");";

  private final ObjectMapper mapper = new ObjectMapper();
  private final CurrentUser ana = new CurrentUser("user-ana");

  private ListAppender<ILoggingEvent> appender;
  private Logger root;
  private Level previousLevel;

  @BeforeEach
  void attach() {
    root = (Logger) LoggerFactory.getLogger(Logger.ROOT_LOGGER_NAME);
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
    SecurityContextHolder.clearContext();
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

  private void assertNoSecrets() {
    assertThat(String.join("\n", messages())).doesNotContain("TOP-SECRET").doesNotContain("secret");
  }

  private Snippet snippet() {
    return new Snippet(UUID.randomUUID(), "n", "d", "printscript", "1.1", null, "user-ana");
  }

  private SnippetService snippetService(
      SnippetRepository snippets,
      LanguageClient language,
      PermissionClient permissions,
      AuthorizationService authorization,
      SnippetStorage storage) {
    RulesService rules = mock(RulesService.class);
    when(rules.get(any(CurrentUser.class), any(), eq(RuleKind.LINT)))
        .thenReturn(
            new RuleConfigResponse(
                "printscript", RuleKind.LINT, true, mapper.readTree("{\"secret\":1}")));
    return new SnippetService(
        snippets,
        language,
        permissions,
        authorization,
        rules,
        mock(ApplicationEventPublisher.class),
        storage);
  }

  @Test
  void snippetCreatedUpdatedAndDeletedAreLoggedWithoutContent() {
    SnippetRepository snippets = mock(SnippetRepository.class);
    LanguageClient language = mock(LanguageClient.class);
    PermissionClient permissions = mock(PermissionClient.class);
    AuthorizationService authorization = mock(AuthorizationService.class);
    SnippetStorage storage = mock(SnippetStorage.class);
    when(language.validate(any(), any(), any())).thenReturn(new ValidationResult(true, List.of()));
    when(language.lint(any(), any(), any(), any())).thenReturn(List.of());
    when(snippets.save(any(Snippet.class))).thenAnswer(i -> i.getArgument(0));
    SnippetService service =
        snippetService(snippets, language, permissions, authorization, storage);

    var created = service.create(ana, "Hola", "d", "printscript", "1.1", SECRET);

    ILoggingEvent createdEvent = event("snippet.created");
    assertThat(createdEvent.getFormattedMessage())
        .isEqualTo(
            "snippet.created snippetId=%s language=printscript version=1.1 sizeBytes=%d"
                .formatted(
                    created.id(), SECRET.getBytes(java.nio.charset.StandardCharsets.UTF_8).length));
    assertThat(createdEvent.getMDCPropertyMap())
        .containsEntry("snippetId", created.id().toString());

    Snippet existing = snippet();
    when(authorization.require(ana, existing.getId(), PermissionAction.WRITE))
        .thenReturn(PermissionRole.OWNER);
    when(snippets.findByIdForUpdate(existing.getId())).thenReturn(Optional.of(existing));
    when(permissions.usersOf(existing.getId())).thenReturn(List.of());
    when(storage.get(existing.getId())).thenReturn(SECRET);
    service.update(
        ana, existing.getId(), new UpdateSnippetRequest("nuevo", null, null, null, null));
    assertThat(event("snippet.updated").getFormattedMessage())
        .isEqualTo(
            "snippet.updated snippetId=%s contentChanged=false changedFields=[name]"
                .formatted(existing.getId()));

    service.delete(ana, existing.getId());
    assertThat(event("snippet.deleted").getFormattedMessage())
        .isEqualTo("snippet.deleted snippetId=" + existing.getId());
    assertThat(MDC.getCopyOfContextMap()).isNullOrEmpty();
    assertNoSecrets();
  }

  @Test
  void sharingIsLogged() {
    AuthorizationService authorization = mock(AuthorizationService.class);
    UUID id = UUID.randomUUID();
    when(authorization.require(ana, id, PermissionAction.SHARE)).thenReturn(PermissionRole.OWNER);

    new SharingService(authorization, mock(PermissionClient.class)).share(ana, id, "user-juan");

    assertThat(event("snippet.shared").getFormattedMessage())
        .isEqualTo("snippet.shared snippetId=%s targetUserId=user-juan role=READ".formatted(id));
  }

  @Test
  void rulesUpdatedIsLoggedWithoutTheRulesJson() {
    SnippetRepository snippets = mock(SnippetRepository.class);
    PermissionClient permissions = mock(PermissionClient.class);
    RulesService rules = mock(RulesService.class);
    SnippetStorage storage = mock(SnippetStorage.class);
    JsonNode config = mapper.readTree("{\"secret\":true}");
    Snippet a = snippet();
    when(rules.save(ana, "printscript", RuleKind.LINT, config))
        .thenReturn(new RuleConfigResponse("printscript", RuleKind.LINT, false, config));
    when(permissions.idsFor("user-ana", PermissionRole.OWNER))
        .thenReturn(List.of(new SnippetPermission(a.getId(), PermissionRole.OWNER)));
    when(snippets.findAllById(any())).thenReturn(List.of(a));
    when(storage.get(a.getId())).thenReturn(SECRET);
    RuleApplier applier =
        new RuleApplier(
            snippets,
            permissions,
            rules,
            mock(TaskPublisher.class),
            new TasksProperties(
                "tasks:printscript",
                "tasks:results",
                "snippet-service",
                java.time.Duration.ofSeconds(1),
                3,
                true,
                java.time.Duration.ofSeconds(1),
                java.time.Duration.ofSeconds(1),
                java.time.Duration.ofSeconds(1),
                3,
                java.time.Duration.ofSeconds(1)),
            storage);

    applier.saveAndEnqueue(ana, "printscript", RuleKind.LINT, config);

    assertThat(event("rules.updated").getFormattedMessage())
        .isEqualTo("rules.updated language=printscript kind=LINT queuedTasks=1");
    assertNoSecrets();
  }

  @Test
  void taskResultsAndFormatAreLoggedAndStaleOnesAreDebug() {
    SnippetRepository snippets = mock(SnippetRepository.class);
    SnippetStorage storage = mock(SnippetStorage.class);
    SnippetTestRepository tests = mock(SnippetTestRepository.class);
    RuleApplier applier = mock(RuleApplier.class);
    ResultProcessor processor = new ResultProcessor(snippets, storage, tests, applier);
    Snippet s = snippet();
    UUID lintTask = UUID.randomUUID();
    UUID formatTask = UUID.randomUUID();
    s.markLintPending(Instant.now().minusSeconds(2), 1, lintTask);
    s.markFormatPending(Instant.now().minusSeconds(2), 0, formatTask);
    when(snippets.findByIdForUpdate(s.getId())).thenReturn(Optional.of(s));
    when(storage.get(s.getId())).thenReturn(SECRET);
    String hash = ContentHash.sha256(SECRET);

    processor.apply(result(lintTask, s, TaskType.LINT, hash, null));
    ILoggingEvent applied = event("task.result.applied");
    assertThat(applied.getFormattedMessage())
        .startsWith(
            "task.result.applied snippetId=%s taskId=%s type=LINT status=OK attempts=1 latencyMs="
                .formatted(s.getId(), lintTask));
    assertThat(applied.getMDCPropertyMap())
        .containsEntry("snippetId", s.getId().toString())
        .containsEntry("taskId", lintTask.toString())
        .containsEntry("taskType", "LINT");

    processor.apply(result(formatTask, s, TaskType.FORMAT, hash, "println(\"secret-formatted\");"));
    assertThat(event("format.applied").getFormattedMessage())
        .isEqualTo(
            "format.applied snippetId=%s taskId=%s changed=true lintRequeued=true"
                .formatted(s.getId(), formatTask));

    processor.apply(result(UUID.randomUUID(), s, TaskType.LINT, hash, null));
    ILoggingEvent stale = event("task.result.stale");
    assertThat(stale.getLevel()).isEqualTo(Level.DEBUG);
    assertNoSecrets();
    assertThat(MDC.getCopyOfContextMap()).isNullOrEmpty();
  }

  @Test
  void testRunFinishedIsLoggedWithoutInputsOrOutputs() {
    SnippetRepository snippets = mock(SnippetRepository.class);
    SnippetStorage storage = mock(SnippetStorage.class);
    SnippetTestRepository tests = mock(SnippetTestRepository.class);
    ResultProcessor processor =
        new ResultProcessor(snippets, storage, tests, mock(RuleApplier.class));
    Snippet s = snippet();
    UUID task = UUID.randomUUID();
    SnippetTest test =
        new SnippetTest(
            UUID.randomUUID(), s.getId(), "t", List.of("secret-in"), List.of("secret-out"));
    test.markPending(Instant.now(), 0, task);
    when(snippets.findByIdForUpdate(s.getId())).thenReturn(Optional.of(s));
    when(storage.get(s.getId())).thenReturn(SECRET);
    when(tests.findByTaskId(task)).thenReturn(Optional.of(test));

    processor.apply(
        new TaskResultEvent(
            task,
            s.getId(),
            TaskType.TEST,
            ContentHash.sha256(SECRET),
            1,
            ResultStatus.OK,
            true,
            null,
            null,
            List.of("secret-out"),
            true,
            null));

    assertThat(event("test.run.finished").getFormattedMessage())
        .isEqualTo(
            "test.run.finished snippetId=%s testId=%s result=PASSED"
                .formatted(s.getId(), test.getId()));
    assertNoSecrets();
  }

  @Test
  void runSessionFinishedLogsCloseCodeAndDuration() {
    UUID id = UUID.randomUUID();
    Map<String, Object> attrs = new HashMap<>();
    attrs.put("u", "user-ana");
    attrs.put("s", id);
    attrs.put("r", "req-1");

    LogContext.runSessionFinished(
        (org.slf4j.Logger) LoggerFactory.getLogger("test"),
        attrs,
        "u",
        "s",
        "r",
        1000,
        System.nanoTime());

    ILoggingEvent e = event("run.session.finished");
    assertThat(e.getFormattedMessage())
        .matches("run.session.finished snippetId=%s closeCode=1000 durationMs=\\d+".formatted(id));
    assertThat(e.getMDCPropertyMap())
        .containsEntry("userId", "user-ana")
        .containsEntry("requestId", "req-1");
    assertThat(MDC.getCopyOfContextMap()).isNullOrEmpty();
  }

  @Test
  void logContextRestoresThePreviousMdc() {
    MDC.put("requestId", "req-1");
    try (LogContext.Scope ignored = LogContext.with("snippetId", "s1", "requestId", "other")) {
      assertThat(MDC.get("snippetId")).isEqualTo("s1");
      assertThat(MDC.get("requestId")).isEqualTo("other");
    }
    assertThat(MDC.get("snippetId")).isNull();
    assertThat(MDC.get("requestId")).isEqualTo("req-1");
  }

  @Test
  void taskEventCarriesTheRequestIdFromTheMdc() {
    Snippet s = snippet();
    MDC.put(RequestId.MDC_KEY, "req-42");

    TaskEvent event = TaskEvent.of(s, SECRET, TaskType.LINT, "{}");

    assertThat(event.requestId()).isEqualTo("req-42");
    assertThat(mapper.readTree(mapper.writeValueAsString(event)).get("requestId").asString())
        .isEqualTo("req-42");
    MDC.clear();
    assertThat(TaskEvent.of(s, SECRET, TaskType.LINT, "{}").requestId()).isNull();
  }

  @Test
  void userIdFilterSetsTheUserDuringTheRequestAndClearsIt() throws Exception {
    SecurityContextHolder.getContext()
        .setAuthentication(
            UsernamePasswordAuthenticationToken.authenticated(
                "auth0|abc", null, AuthorityUtils.NO_AUTHORITIES));
    String[] seen = new String[1];
    var filter = newUserIdFilter();

    filter.doFilter(
        new MockHttpServletRequest(),
        new MockHttpServletResponse(),
        (req, res) -> seen[0] = MDC.get("userId"));

    assertThat(seen[0]).isEqualTo("auth0|abc");
    assertThat(MDC.get("userId")).isNull();
  }

  private static jakarta.servlet.Filter newUserIdFilter() throws Exception {
    Class<?> type = Class.forName("com.ingsis.snippets.common.identity.UserIdMdcFilter");
    var ctor = type.getDeclaredConstructor();
    ctor.setAccessible(true);
    return (jakarta.servlet.Filter) ctor.newInstance();
  }

  private TaskResultEvent result(
      UUID task, Snippet s, TaskType type, String hash, String formatted) {
    return new TaskResultEvent(
        task, s.getId(), type, hash, 1, ResultStatus.OK, true, null, formatted, null, null, null);
  }
}
