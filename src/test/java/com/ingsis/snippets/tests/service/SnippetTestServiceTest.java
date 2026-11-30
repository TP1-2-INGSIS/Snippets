package com.ingsis.snippets.tests.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.verify;

import com.ingsis.snippets.authorization.AuthorizationService;
import com.ingsis.snippets.clients.language.LanguageClient;
import com.ingsis.snippets.clients.language.TestResult;
import com.ingsis.snippets.clients.permission.PermissionAction;
import com.ingsis.snippets.clients.permission.PermissionRole;
import com.ingsis.snippets.common.error.DownstreamException;
import com.ingsis.snippets.common.error.NotFoundException;
import com.ingsis.snippets.common.identity.CurrentUser;
import com.ingsis.snippets.snippet.model.Snippet;
import com.ingsis.snippets.snippet.repository.SnippetRepository;
import com.ingsis.snippets.snippet.storage.SnippetStorage;
import com.ingsis.snippets.tasks.TaskEvent;
import com.ingsis.snippets.tasks.TaskPublisher;
import com.ingsis.snippets.tasks.TaskType;
import com.ingsis.snippets.tasks.TasksProperties;
import com.ingsis.snippets.tests.dto.TestRequest;
import com.ingsis.snippets.tests.dto.TestRunResult;
import com.ingsis.snippets.tests.model.SnippetTest;
import com.ingsis.snippets.tests.model.TestStatus;
import com.ingsis.snippets.tests.repository.SnippetTestRepository;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentMatchers;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

@ExtendWith(MockitoExtension.class)
class SnippetTestServiceTest {

  private final CurrentUser ana = new CurrentUser("user-ana");

  @Mock private SnippetTestRepository testsRepo;

  @Mock private SnippetRepository snippets;

  @Mock private AuthorizationService authorization;

  @Mock private LanguageClient language;

  @Mock private SnippetStorage storage;

  @Mock private TaskPublisher publisher;

  private final TasksProperties props =
      new TasksProperties(
          "tasks",
          "results",
          "g",
          Duration.ofMinutes(5),
          3,
          false,
          Duration.ofSeconds(1),
          Duration.ofSeconds(1),
          Duration.ofSeconds(1),
          5,
          Duration.ofSeconds(1));

  private SnippetTestService service;

  @BeforeEach
  void setUp() {
    service =
        new SnippetTestService(
            testsRepo, snippets, authorization, language, storage, publisher, props);
    lenient().when(storage.get(ArgumentMatchers.any())).thenReturn("from-storage");
  }

  private Snippet snippet(UUID id) {
    return new Snippet(id, "n", null, "printscript", "1.1", "println(name);", "user-ana");
  }

  private SnippetTest test(UUID snippetId, UUID testId) {
    return new SnippetTest(testId, snippetId, "t", List.of("Ana"), List.of("Hola Ana"));
  }

  @Test
  void createRequiresWriteAndStartsNotRun() {
    UUID snippetId = UUID.randomUUID();
    given(authorization.require(ana, snippetId, PermissionAction.WRITE))
        .willReturn(PermissionRole.OWNER);
    given(snippets.findById(snippetId)).willReturn(Optional.of(snippet(snippetId)));
    given(testsRepo.save(any(SnippetTest.class))).willAnswer(i -> i.getArgument(0));

    var view =
        service.create(ana, snippetId, new TestRequest("t", List.of("Ana"), List.of("Hola Ana")));

    assertThat(view.lastStatus()).isEqualTo(TestStatus.NOT_RUN);
    assertThat(view.inputs()).containsExactly("Ana");
  }

  @Test
  void runPassedStoresPassed() {
    UUID snippetId = UUID.randomUUID();
    UUID testId = UUID.randomUUID();
    given(authorization.require(ana, snippetId, PermissionAction.READ))
        .willReturn(PermissionRole.READ);
    given(snippets.findById(snippetId)).willReturn(Optional.of(snippet(snippetId)));
    given(testsRepo.findByIdAndSnippetId(testId, snippetId))
        .willReturn(Optional.of(test(snippetId, testId)));
    given(language.test(eq("printscript"), any(), any(), any(), any()))
        .willReturn(new TestResult(true, List.of("Hola Ana"), List.of("Hola Ana"), null));

    TestRunResult result = service.run(ana, snippetId, testId);

    assertThat(result.status()).isEqualTo(TestStatus.PASSED);
    verify(testsRepo).save(any(SnippetTest.class));
  }

  @Test
  void runNotPassedStoresFailed() {
    UUID snippetId = UUID.randomUUID();
    UUID testId = UUID.randomUUID();
    given(authorization.require(ana, snippetId, PermissionAction.READ))
        .willReturn(PermissionRole.READ);
    given(snippets.findById(snippetId)).willReturn(Optional.of(snippet(snippetId)));
    given(testsRepo.findByIdAndSnippetId(testId, snippetId))
        .willReturn(Optional.of(test(snippetId, testId)));
    given(language.test(any(), any(), any(), any(), any()))
        .willReturn(new TestResult(false, List.of("Hola Ana"), List.of("Hola  Ana"), null));

    TestRunResult result = service.run(ana, snippetId, testId);

    assertThat(result.status()).isEqualTo(TestStatus.FAILED);
    assertThat(result.actualOutputs()).containsExactly("Hola  Ana");
  }

  @Test
  void failedRunKeepsLanguagesErrorMessageAndAPassClearsIt() {
    UUID snippetId = UUID.randomUUID();
    UUID testId = UUID.randomUUID();
    SnippetTest test = test(snippetId, testId);
    given(authorization.require(ana, snippetId, PermissionAction.READ))
        .willReturn(PermissionRole.READ);
    given(snippets.findById(snippetId)).willReturn(Optional.of(snippet(snippetId)));
    given(testsRepo.findByIdAndSnippetId(testId, snippetId)).willReturn(Optional.of(test));
    given(language.test(any(), any(), any(), any(), any()))
        .willReturn(
            new TestResult(
                false,
                List.of("a"),
                List.of(),
                new com.ingsis.snippets.clients.language.SourceError(
                    "runtime", "Division by zero", 3, 7)));

    service.run(ana, snippetId, testId);
    assertThat(test.getLastError()).isEqualTo("Division by zero");
    assertThat(com.ingsis.snippets.tests.dto.TestView.of(test).lastError())
        .isEqualTo("Division by zero");

    given(language.test(any(), any(), any(), any(), any()))
        .willReturn(new TestResult(true, List.of("a"), List.of("a"), null));
    service.run(ana, snippetId, testId);
    assertThat(test.getLastStatus()).isEqualTo(TestStatus.PASSED);
    assertThat(test.getLastError()).isNull();
  }

  @Test
  void runPropagatesDownstreamFailure() {
    UUID snippetId = UUID.randomUUID();
    UUID testId = UUID.randomUUID();
    given(authorization.require(ana, snippetId, PermissionAction.READ))
        .willReturn(PermissionRole.READ);
    given(snippets.findById(snippetId)).willReturn(Optional.of(snippet(snippetId)));
    given(testsRepo.findByIdAndSnippetId(testId, snippetId))
        .willReturn(Optional.of(test(snippetId, testId)));
    given(language.test(any(), any(), any(), any(), any()))
        .willThrow(new DownstreamException("lang down", null));

    assertThatThrownBy(() -> service.run(ana, snippetId, testId))
        .isInstanceOf(DownstreamException.class);
  }

  @Test
  void testOfAnotherSnippetIsNotFound() {
    UUID snippetId = UUID.randomUUID();
    UUID testId = UUID.randomUUID();
    given(authorization.require(ana, snippetId, PermissionAction.WRITE))
        .willReturn(PermissionRole.OWNER);
    given(testsRepo.findByIdAndSnippetId(testId, snippetId)).willReturn(Optional.empty());

    assertThatThrownBy(() ->
            service.update(ana, snippetId, testId, new TestRequest("t", List.of(), List.of())))
        .isInstanceOf(NotFoundException.class);
  }

  @Test
  @SuppressWarnings("unchecked")
  void enqueueAllMarksEveryTestPendingAndPublishesOneTaskEach() {
    UUID snippetId = UUID.randomUUID();
    SnippetTest one = test(snippetId, UUID.randomUUID());
    SnippetTest two = test(snippetId, UUID.randomUUID());
    given(snippets.findById(snippetId)).willReturn(Optional.of(snippet(snippetId)));
    given(testsRepo.findBySnippetId(snippetId)).willReturn(List.of(one, two));

    assertThat(service.enqueueAll(snippetId)).isEqualTo(2);

    assertThat(one.getLastStatus()).isEqualTo(TestStatus.PENDING);
    assertThat(two.getLastStatus()).isEqualTo(TestStatus.PENDING);
    assertThat(one.getTaskId()).isNotNull().isNotEqualTo(two.getTaskId());
    org.mockito.ArgumentCaptor<List<TaskEvent>> events =
        org.mockito.ArgumentCaptor.forClass(List.class);
    verify(publisher).publishAfterCommit(events.capture());
    assertThat(events.getValue()).hasSize(2);
    TaskEvent event = events.getValue().get(0);
    assertThat(event.type()).isEqualTo(TaskType.TEST);
    assertThat(event.taskId()).isEqualTo(one.getTaskId());
    assertThat(event.inputs()).containsExactly("Ana");
    assertThat(event.expectedOutputs()).containsExactly("Hola Ana");
    assertThat(event.content()).isEqualTo("from-storage");
    verify(language, org.mockito.Mockito.never()).test(any(), any(), any(), any(), any());
  }

  @Test
  void enqueueAllOnMissingSnippetOrWithoutTestsDoesNothing() {
    UUID snippetId = UUID.randomUUID();
    given(snippets.findById(snippetId)).willReturn(Optional.empty());
    assertThat(service.enqueueAll(snippetId)).isZero();

    UUID other = UUID.randomUUID();
    given(snippets.findById(other)).willReturn(Optional.of(snippet(other)));
    given(testsRepo.findBySnippetId(other)).willReturn(List.of());
    assertThat(service.enqueueAll(other)).isZero();

    verify(publisher, org.mockito.Mockito.never()).publishAfterCommit(any());
  }

  @Test
  void enqueueAllFailsTheTestsWhenTheContentCannotBeLoaded() {
    UUID snippetId = UUID.randomUUID();
    SnippetTest t = test(snippetId, UUID.randomUUID());
    given(snippets.findById(snippetId)).willReturn(Optional.of(snippet(snippetId)));
    given(testsRepo.findBySnippetId(snippetId)).willReturn(List.of(t));
    given(storage.get(snippetId)).willThrow(new DownstreamException("assets down", null));

    assertThat(service.enqueueAll(snippetId)).isZero();

    assertThat(t.getLastStatus()).isEqualTo(TestStatus.FAILED);
    verify(publisher, org.mockito.Mockito.never()).publishAfterCommit(any());
  }

  @Test
  void requeueStalledRepublishesWithANewTaskAndCountsAttempts() {
    UUID snippetId = UUID.randomUUID();
    SnippetTest t = test(snippetId, UUID.randomUUID());
    UUID oldTask = UUID.randomUUID();
    t.markPending(Instant.now().minusSeconds(3600), 1, oldTask);
    Instant now = Instant.now();
    given(testsRepo.findStalled(eq(TestStatus.PENDING), any())).willReturn(List.of(t));
    given(snippets.findById(snippetId)).willReturn(Optional.of(snippet(snippetId)));

    assertThat(service.requeueStalled(now)).isEqualTo(1);

    assertThat(t.getLastStatus()).isEqualTo(TestStatus.PENDING);
    assertThat(t.getAttempts()).isEqualTo(2);
    assertThat(t.getTaskId()).isNotEqualTo(oldTask);
    verify(publisher).publishAfterCommit(any());
  }

  @Test
  void requeueStalledGivesUpAfterMaxRequeuesAndSkipsDeletedSnippets() {
    UUID snippetId = UUID.randomUUID();
    SnippetTest exhausted = test(snippetId, UUID.randomUUID());
    exhausted.markPending(Instant.now().minusSeconds(3600), 3, UUID.randomUUID());
    UUID gone = UUID.randomUUID();
    SnippetTest orphan = test(gone, UUID.randomUUID());
    orphan.markPending(Instant.now().minusSeconds(3600), 0, UUID.randomUUID());
    given(testsRepo.findStalled(eq(TestStatus.PENDING), any()))
        .willReturn(List.of(exhausted, orphan));
    given(snippets.findById(gone)).willReturn(Optional.empty());

    assertThat(service.requeueStalled(Instant.now())).isZero();

    assertThat(exhausted.getLastStatus()).isEqualTo(TestStatus.FAILED);
    verify(publisher, org.mockito.Mockito.never()).publishAfterCommit(any());
  }

  @Test
  void recordRunPersistsTheStatusOfAnExistingTest() {
    UUID snippetId = UUID.randomUUID();
    UUID testId = UUID.randomUUID();
    SnippetTest t = test(snippetId, testId);
    given(testsRepo.findById(testId)).willReturn(Optional.of(t));

    service.recordRun(testId, TestStatus.PASSED);

    assertThat(t.getLastStatus()).isEqualTo(TestStatus.PASSED);
    verify(testsRepo).save(t);

    given(testsRepo.findById(testId)).willReturn(Optional.empty());
    service.recordRun(testId, TestStatus.FAILED);
    verify(testsRepo, org.mockito.Mockito.times(1)).save(any());
  }

  @Test
  void runSendsTheContentLoadedFromStorage() {
    UUID snippetId = UUID.randomUUID();
    UUID testId = UUID.randomUUID();
    given(authorization.require(ana, snippetId, PermissionAction.READ))
        .willReturn(com.ingsis.snippets.clients.permission.PermissionRole.READ);
    given(snippets.findById(snippetId)).willReturn(Optional.of(snippet(snippetId)));
    given(testsRepo.findByIdAndSnippetId(testId, snippetId))
        .willReturn(Optional.of(test(snippetId, testId)));
    given(language.test(any(), any(), any(), any(), any()))
        .willReturn(new TestResult(true, List.of(), List.of(), null));

    service.run(ana, snippetId, testId);

    verify(language).test(eq("printscript"), eq("from-storage"), eq("1.1"), any(), any());
  }
}
