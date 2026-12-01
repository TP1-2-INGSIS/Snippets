package com.ingsis.snippets.tasks;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;

import com.ingsis.snippets.snippet.model.FormatStatus;
import com.ingsis.snippets.snippet.model.LintStatus;
import com.ingsis.snippets.snippet.model.Snippet;
import com.ingsis.snippets.snippet.repository.SnippetRepository;
import com.ingsis.snippets.snippet.service.RuleApplier;
import com.ingsis.snippets.snippet.storage.SnippetStorage;
import com.ingsis.snippets.tasks.TaskResultEvent.ResultError;
import com.ingsis.snippets.tests.model.SnippetTest;
import com.ingsis.snippets.tests.model.TestStatus;
import com.ingsis.snippets.tests.repository.SnippetTestRepository;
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
class ResultProcessorTest {

  private static final UUID LINT_TASK = UUID.randomUUID();

  private static final UUID FORMAT_TASK = UUID.randomUUID();

  @Mock private SnippetRepository snippets;

  @Mock private SnippetStorage storage;

  @Mock private SnippetTestRepository testsRepo;

  @Mock private RuleApplier ruleApplier;

  private ResultProcessor processor;

  private Snippet snippet;

  @BeforeEach
  void setUp() {
    processor = new ResultProcessor(snippets, storage, testsRepo, ruleApplier);
    lenient().when(storage.get(ArgumentMatchers.any())).thenReturn("from-storage");
    snippet = new Snippet(UUID.randomUUID(), "n", null, "printscript", "1.1", "code", "ana");
    snippet.markLintPending(java.time.Instant.now(), 0, LINT_TASK);
    snippet.markFormatPending(java.time.Instant.now(), 0, FORMAT_TASK);
    given(snippets.findByIdForUpdate(snippet.getId())).willReturn(Optional.of(snippet));
  }

  private TaskResultEvent result(
      TaskType type, ResultStatus status, List<ResultError> errors, String formatted) {
    return new TaskResultEvent(
        type == TaskType.FORMAT ? FORMAT_TASK : LINT_TASK,
        snippet.getId(),
        type,
        ContentHash.sha256("from-storage"),
        1,
        status,
        status == ResultStatus.OK,
        errors,
        formatted,
        null,
        null,
        null);
  }

  private SnippetTest pendingTest(UUID taskId) {
    SnippetTest test =
        new SnippetTest(UUID.randomUUID(), snippet.getId(), "t", List.of(), List.of("a"));
    test.markPending(java.time.Instant.now(), 0, taskId);
    given(testsRepo.findByTaskId(taskId)).willReturn(Optional.of(test));
    return test;
  }

  private TaskResultEvent testResult(
      UUID taskId, ResultStatus status, Boolean passed, String hash) {
    return new TaskResultEvent(
        taskId,
        snippet.getId(),
        TaskType.TEST,
        hash,
        1,
        status,
        true,
        null,
        null,
        null,
        passed,
        null);
  }

  @Test
  void testResultPassedMarksThePendingTestPassed() {
    UUID task = UUID.randomUUID();
    SnippetTest test = pendingTest(task);

    assertThat(
            processor.apply(
                testResult(task, ResultStatus.OK, true, ContentHash.sha256("from-storage"))))
        .isTrue();

    assertThat(test.getLastStatus()).isEqualTo(TestStatus.PASSED);
    verify(testsRepo).save(test);
  }

  @Test
  void testResultNotPassedOrNotOkMarksTheTestFailed() {
    UUID task = UUID.randomUUID();
    SnippetTest test = pendingTest(task);
    String hash = ContentHash.sha256("from-storage");

    processor.apply(testResult(task, ResultStatus.OK, false, hash));
    assertThat(test.getLastStatus()).isEqualTo(TestStatus.FAILED);

    test.markPending(java.time.Instant.now(), 0, task);
    processor.apply(testResult(task, ResultStatus.INVALID_SOURCE, true, hash));
    assertThat(test.getLastStatus()).isEqualTo(TestStatus.FAILED);

    test.markPending(java.time.Instant.now(), 0, task);
    processor.apply(testResult(task, ResultStatus.OK, null, hash));
    assertThat(test.getLastStatus()).isEqualTo(TestStatus.FAILED);
  }

  @Test
  void failedTestKeepsTheWorkerMessageUntilItIsRunAgainOrPasses() {
    UUID task = UUID.randomUUID();
    SnippetTest test = pendingTest(task);
    String hash = ContentHash.sha256("from-storage");

    processor.apply(withMessage(testResult(task, ResultStatus.FAILED, null, hash), "boom"));
    assertThat(test.getLastStatus()).isEqualTo(TestStatus.FAILED);
    assertThat(test.getLastError()).isEqualTo("boom");

    test.markPending(java.time.Instant.now(), 1, task);
    assertThat(test.getLastError()).isNull();

    processor.apply(withMessage(testResult(task, ResultStatus.OK, true, hash), "ignored"));
    assertThat(test.getLastStatus()).isEqualTo(TestStatus.PASSED);
    assertThat(test.getLastError()).isNull();
  }

  @Test
  void failedLintKeepsTheWorkerMessageAndOtherStatusesClearIt() {
    processor.apply(
        withMessage(
            result(TaskType.LINT, ResultStatus.FAILED, null, null),
            "Tiempo de ejecución agotado (10 s)"));
    assertThat(snippet.getLintStatus()).isEqualTo(LintStatus.FAILED);
    assertThat(snippet.getLintError()).isEqualTo("Tiempo de ejecución agotado (10 s)");

    snippet.markLintPending(java.time.Instant.now(), 0, LINT_TASK);
    assertThat(snippet.getLintError()).isNull();

    processor.apply(withMessage(result(TaskType.LINT, ResultStatus.FAILED, null, null), "x"));
    processor.apply(result(TaskType.LINT, ResultStatus.OK, List.of(), null));
    assertThat(snippet.getLintStatus()).isEqualTo(LintStatus.COMPLIANT);
    assertThat(snippet.getLintError()).isNull();
  }

  private static TaskResultEvent withMessage(TaskResultEvent r, String message) {
    return new TaskResultEvent(
        r.taskId(),
        r.snippetId(),
        r.type(),
        r.contentHash(),
        r.attempts(),
        r.status(),
        r.success(),
        r.errors(),
        r.formattedContent(),
        r.outputs(),
        r.passed(),
        message);
  }

  @Test
  void testResultForAReplacedTaskOrOldContentIsIgnored() {
    UUID unknown = UUID.randomUUID();
    given(testsRepo.findByTaskId(unknown)).willReturn(Optional.empty());

    assertThat(
            processor.apply(
                testResult(unknown, ResultStatus.OK, true, ContentHash.sha256("from-storage"))))
        .isFalse();
    assertThat(
            processor.apply(testResult(unknown, ResultStatus.OK, true, ContentHash.sha256("old"))))
        .isFalse();
    verify(testsRepo, org.mockito.Mockito.never()).save(any());
  }

  @Test
  void lintOkWithoutErrorsIsCompliant() {
    assertThat(processor.apply(result(TaskType.LINT, ResultStatus.OK, List.of(), null))).isTrue();

    assertThat(snippet.getLintStatus()).isEqualTo(LintStatus.COMPLIANT);
    assertThat(snippet.getLintViolations()).isEmpty();
    verify(snippets).save(snippet);
  }

  @Test
  void lintOkWithErrorsIsNonCompliantWithViolations() {
    processor.apply(
        result(TaskType.LINT, ResultStatus.OK, List.of(new ResultError("r", "m", 1, null)), null));

    assertThat(snippet.getLintStatus()).isEqualTo(LintStatus.NON_COMPLIANT);
    assertThat(snippet.getLintViolations()).hasSize(1);
    assertThat(snippet.getLintViolations().get(0).rule()).isEqualTo("r");
  }

  @Test
  void lintInvalidSourceAndFailedAreFailed() {
    processor.apply(
        result(
            TaskType.LINT,
            ResultStatus.INVALID_SOURCE,
            List.of(new ResultError("syntax", "bad", 1, 1)),
            null));
    assertThat(snippet.getLintStatus()).isEqualTo(LintStatus.FAILED);
    assertThat(snippet.getLintViolations()).hasSize(1);

    processor.apply(result(TaskType.LINT, ResultStatus.FAILED, null, null));
    assertThat(snippet.getLintStatus()).isEqualTo(LintStatus.FAILED);
  }

  @Test
  void formatOkOverwritesTheOriginalAndEnqueuesALint() {
    snippet.setFormatStatus(FormatStatus.PENDING);

    assertThat(processor.apply(result(TaskType.FORMAT, ResultStatus.OK, null, "pretty"))).isTrue();

    verify(storage).save(snippet.getId(), "pretty");
    verify(ruleApplier).enqueueLint(snippet);
    assertThat(snippet.getFormatStatus()).isEqualTo(FormatStatus.DONE);
  }

  @Test
  void formatOkWithTheSameContentOnlyMarksDone() {
    snippet.setFormatStatus(FormatStatus.PENDING);

    processor.apply(result(TaskType.FORMAT, ResultStatus.OK, null, "from-storage"));

    verify(storage, never()).save(any(), any());
    verify(ruleApplier, never()).enqueueLint(any());
    assertThat(snippet.getFormatStatus()).isEqualTo(FormatStatus.DONE);
  }

  @Test
  void anInFlightFormatBecomesStaleWhenTheSnippetIsInvalidated() {
    // un update de solo versión invalida el FORMAT en vuelo (task FORMAT_TASK)
    snippet.invalidatePendingFormat();

    assertThat(processor.apply(result(TaskType.FORMAT, ResultStatus.OK, null, "pretty"))).isFalse();

    verify(storage, never()).save(any(), any());
    verify(ruleApplier, never()).enqueueLint(any());
  }

  @Test
  void theSnippetIsLoadedWithTheWriteLock() {
    processor.apply(result(TaskType.FORMAT, ResultStatus.OK, null, "pretty"));

    verify(snippets).findByIdForUpdate(snippet.getId());
    verify(snippets, never()).findById(any());
  }

  @Test
  void aFormatResultIsDiscardedAfterTheUserEditedTheContent() {
    // con el lock tomado, la edición ya commiteó: el contenido actual no es el del resultado
    given(storage.get(snippet.getId())).willReturn("edited by the user");

    assertThat(processor.apply(result(TaskType.FORMAT, ResultStatus.OK, null, "pretty"))).isFalse();

    verify(storage, never()).save(any(), any());
    verify(ruleApplier, never()).enqueueLint(any());
  }

  @Test
  void aRedeliveredFormatWhoseWriteAlreadyLandedCompletesTheMissingSteps() {
    // Assets ya tiene el formateado pero el commit falló: el hash del eco es el del original
    snippet.setFormatStatus(FormatStatus.PENDING);
    given(storage.get(snippet.getId())).willReturn("pretty");

    assertThat(processor.apply(result(TaskType.FORMAT, ResultStatus.OK, null, "pretty"))).isTrue();

    assertThat(snippet.getFormatStatus()).isEqualTo(FormatStatus.DONE);
    verify(ruleApplier).enqueueLint(snippet);
    verify(storage, never()).save(any(), any());
  }

  @Test
  void aFormatResultForOldContentIsDiscarded() {
    TaskResultEvent old =
        new TaskResultEvent(
            FORMAT_TASK,
            snippet.getId(),
            TaskType.FORMAT,
            ContentHash.sha256("something else"),
            1,
            ResultStatus.OK,
            true,
            null,
            "pretty",
            null,
            null,
            null);

    assertThat(processor.apply(old)).isFalse();

    verify(storage, never()).save(any(), any());
  }

  @Test
  void aFailingOverwritePropagatesAndLeavesNoDoneBehind() {
    snippet.setFormatStatus(FormatStatus.PENDING);
    org.mockito.Mockito.doThrow(new RuntimeException("assets down"))
        .when(storage)
        .save(any(), any());

    org.assertj.core.api.Assertions.assertThatThrownBy(
            () -> processor.apply(result(TaskType.FORMAT, ResultStatus.OK, null, "pretty")))
        .isInstanceOf(RuntimeException.class);

    assertThat(snippet.getFormatStatus()).isEqualTo(FormatStatus.PENDING);
    verify(ruleApplier, never()).enqueueLint(any());
  }

  @Test
  void formatNotOkOrWithoutContentIsFailed() {
    processor.apply(result(TaskType.FORMAT, ResultStatus.INVALID_SOURCE, null, null));
    assertThat(snippet.getFormatStatus()).isEqualTo(FormatStatus.FAILED);

    snippet.setFormatStatus(FormatStatus.PENDING);
    processor.apply(result(TaskType.FORMAT, ResultStatus.OK, null, null));
    assertThat(snippet.getFormatStatus()).isEqualTo(FormatStatus.FAILED);
    verify(storage, never()).save(any(), any());
  }

  @Test
  void applyingTwiceIsHarmless() {
    TaskResultEvent event = result(TaskType.FORMAT, ResultStatus.OK, null, "pretty");
    processor.apply(event);
    processor.apply(event);

    verify(storage, org.mockito.Mockito.times(2)).save(snippet.getId(), "pretty");
    assertThat(snippet.getFormatStatus()).isEqualTo(FormatStatus.DONE);
  }

  @Test
  void staleResultIsIgnored() {
    TaskResultEvent stale =
        new TaskResultEvent(
            UUID.randomUUID(),
            snippet.getId(),
            TaskType.LINT,
            ContentHash.sha256("old code"),
            1,
            ResultStatus.OK,
            true,
            List.of(),
            null,
            null,
            null,
            null);

    assertThat(processor.apply(stale)).isFalse();
    assertThat(snippet.getLintStatus()).isEqualTo(LintStatus.PENDING);
    verify(snippets, never()).save(any());
  }

  @Test
  void deletedSnippetAndOtherTypesAreIgnored() {
    UUID gone = UUID.randomUUID();
    given(snippets.findByIdForUpdate(gone)).willReturn(Optional.empty());
    TaskResultEvent deleted =
        new TaskResultEvent(
            UUID.randomUUID(),
            gone,
            TaskType.LINT,
            "h",
            1,
            ResultStatus.OK,
            true,
            null,
            null,
            null,
            null,
            null);

    assertThat(processor.apply(deleted)).isFalse();
    assertThat(processor.apply(result(TaskType.TEST, ResultStatus.OK, null, null))).isFalse();
    verify(snippets, never()).save(any());
  }

  @Test
  void resultOfAReplacedTaskIsIgnored() {
    TaskResultEvent old =
        new TaskResultEvent(
            UUID.randomUUID(),
            snippet.getId(),
            TaskType.LINT,
            ContentHash.sha256("from-storage"),
            1,
            ResultStatus.OK,
            true,
            List.of(),
            null,
            null,
            null,
            null);

    assertThat(processor.apply(old)).isFalse();
    assertThat(snippet.getLintStatus()).isEqualTo(LintStatus.PENDING);
    verify(snippets, never()).save(any());
  }
}
