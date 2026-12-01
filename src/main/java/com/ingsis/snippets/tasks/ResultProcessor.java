package com.ingsis.snippets.tasks;

import com.ingsis.snippets.common.logging.LogContext;
import com.ingsis.snippets.snippet.model.FormatStatus;
import com.ingsis.snippets.snippet.model.LintStatus;
import com.ingsis.snippets.snippet.model.Snippet;
import com.ingsis.snippets.snippet.model.SourceViolation;
import com.ingsis.snippets.snippet.repository.SnippetRepository;
import com.ingsis.snippets.snippet.service.RuleApplier;
import com.ingsis.snippets.snippet.storage.SnippetStorage;
import com.ingsis.snippets.tests.model.SnippetTest;
import com.ingsis.snippets.tests.model.TestStatus;
import com.ingsis.snippets.tests.repository.SnippetTestRepository;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Aplica un resultado de un worker al snippet, en una transacción. Es idempotente: aplicar dos
 * veces el mismo resultado deja el mismo estado. El ACK lo hace quien llama, después del commit.
 */
@Service
public class ResultProcessor {

  private static final Logger log = LoggerFactory.getLogger(ResultProcessor.class);

  private final SnippetRepository snippets;

  private final SnippetStorage storage;

  private final SnippetTestRepository tests;

  private final RuleApplier ruleApplier;

  public ResultProcessor(
      SnippetRepository snippets,
      SnippetStorage storage,
      SnippetTestRepository tests,
      RuleApplier ruleApplier) {
    this.snippets = snippets;
    this.storage = storage;
    this.tests = tests;
    this.ruleApplier = ruleApplier;
  }

  /**
   * @return si el resultado se aplicó (false = snippet borrado, resultado viejo o tipo ignorado)
   */
  @Transactional
  public boolean apply(TaskResultEvent result) {
    Snippet snippet = snippets.findByIdForUpdate(result.snippetId()).orElse(null);
    if (snippet == null) {
      log.debug(
          "task.result.stale snippetId={} taskId={} reason=snippet-deleted",
          result.snippetId(),
          result.taskId());
      return false;
    }
    String current = storage.get(snippet.getId());
    if (isStale(snippet, current, result)) {
      if (alreadyApplied(snippet, current, result)) {
        // Assets se escribió pero el commit (o el encolado del LINT) falló: la redelivery trae el
        // hash del original y parecería vieja. Se completa lo que faltó.
        snippet.setFormatStatus(FormatStatus.DONE);
        ruleApplier.enqueueLint(snippet);
        snippets.save(snippet);
        return true;
      }
      log.debug(
          "task.result.stale snippetId={} taskId={} type={}",
          snippet.getId(),
          result.taskId(),
          result.type());
      return false;
    }
    if (result.type() == TaskType.TEST) {
      return applyTest(result);
    }
    switch (result.type()) {
      case LINT -> applyLint(snippet, result);
      case FORMAT -> applyFormat(snippet, current, result);
      default -> {
        log.debug("Ignoring result {} of type {}", result.taskId(), result.type());
        return false;
      }
    }
    snippets.save(snippet);
    boolean lint = result.type() == TaskType.LINT;
    logApplied(
        result,
        lint ? snippet.getLintAttempts() : snippet.getFormatAttempts(),
        lint ? snippet.getLintRequestedAt() : snippet.getFormatRequestedAt());
    return true;
  }

  private static void logApplied(
      TaskResultEvent result, int storedAttempts, @Nullable Instant requestedAt) {
    int attempts = result.attempts() != null ? result.attempts() : storedAttempts;
    String latency =
        requestedAt == null
            ? ""
            : " latencyMs=" + Math.max(0, Duration.between(requestedAt, Instant.now()).toMillis());
    LogContext.info(
        log,
        "task.result.applied snippetId=%s taskId=%s type=%s status=%s attempts=%d%s"
            .formatted(
                result.snippetId(),
                result.taskId(),
                result.type(),
                result.effectiveStatus(),
                attempts,
                latency),
        LogContext.SNIPPET_ID,
        result.snippetId(),
        LogContext.TASK_ID,
        result.taskId(),
        LogContext.TASK_TYPE,
        result.type());
  }

  /**
   * Viejo si el snippet cambió desde que se encoló la tarea (el hash del eco no coincide) o si no
   * es la última tarea encolada de ese tipo (otro cambio de reglas o un re-encolado la reemplazó).
   */
  static boolean isStale(Snippet snippet, String content, TaskResultEvent result) {
    if (!ContentHash.sha256(content).equals(result.contentHash())) {
      return true;
    }
    UUID current =
        switch (result.type()) {
          case LINT -> snippet.getLintTaskId();
          case FORMAT -> snippet.getFormatTaskId();
          default -> null;
        };
    return current != null && !current.equals(result.taskId());
  }

  /**
   * Un FORMAT vigente, todavía PENDING, cuyo formateado ya es el contenido actual: se escribió en
   * Assets pero no llegó a commitear.
   */
  private static boolean alreadyApplied(Snippet snippet, String current, TaskResultEvent result) {
    return result.type() == TaskType.FORMAT
        && result.effectiveStatus() == ResultStatus.OK
        && result.formattedContent() != null
        && snippet.getFormatStatus() == FormatStatus.PENDING
        && result.taskId().equals(snippet.getFormatTaskId())
        && ContentHash.sha256(current).equals(ContentHash.sha256(result.formattedContent()));
  }

  /**
   * El resultado de un test automático (US 16): PASSED si Language dice {@code passed} y la tarea
   * se procesó; FAILED en cualquier otro caso. Si el test ya no existe o lo reemplazó otra tarea
   * (otro cambio de contenido, un re-encolado), el resultado es viejo y se ignora.
   */
  private boolean applyTest(TaskResultEvent result) {
    SnippetTest test = tests.findByTaskId(result.taskId()).orElse(null);
    if (test == null) {
      log.debug(
          "task.result.stale snippetId={} taskId={} type=TEST reason=unknown-test",
          result.snippetId(),
          result.taskId());
      return false;
    }
    boolean passed =
        result.effectiveStatus() == ResultStatus.OK && Boolean.TRUE.equals(result.passed());
    test.recordRun(passed ? TestStatus.PASSED : TestStatus.FAILED, result.errorMessage());
    tests.save(test);
    LogContext.logTestFinished(log, test.getSnippetId(), test.getId(), passed);
    logApplied(result, test.getAttempts(), test.getRequestedAt());
    return true;
  }

  private static void applyLint(Snippet snippet, TaskResultEvent result) {
    List<SourceViolation> violations =
        result.errorsOrEmpty().stream()
            .map(e -> new SourceViolation(e.rule(), e.message(), e.line(), e.column()))
            .toList();
    snippet.setLintViolations(violations);
    if (result.effectiveStatus() == ResultStatus.OK) {
      snippet.setLintStatus(violations.isEmpty() ? LintStatus.COMPLIANT : LintStatus.NON_COMPLIANT);
    } else {
      snippet.failLint(result.errorMessage());
    }
  }

  /**
   * El formateo asíncrono pisa el original (decisión del responsable del proyecto, D21): queda una
   * sola copia. Si el formateado es igual al actual solo se marca DONE; si difiere se guarda por el
   * mismo camino que {@code SnippetService.update} y se re-encola el LINT, porque el formateo mueve
   * líneas y columnas y las violaciones guardadas quedarían con posiciones viejas. Si escribir
   * falla la excepción se propaga: la transacción revierte, no queda DONE con el contenido viejo y
   * {@link ResultsConsumer} no hace ACK, así que el resultado se reintenta.
   */
  private void applyFormat(Snippet snippet, String current, TaskResultEvent result) {
    String formatted = result.formattedContent();
    if (result.effectiveStatus() != ResultStatus.OK || formatted == null) {
      snippet.setFormatStatus(FormatStatus.FAILED);
      return;
    }
    boolean changed = !formatted.equals(current);
    if (changed) {
      storage.save(snippet.getId(), formatted);
      ruleApplier.enqueueLint(snippet);
    }
    snippet.setFormatStatus(FormatStatus.DONE);
    LogContext.info(
        log,
        "format.applied snippetId=%s taskId=%s changed=%s lintRequeued=%s"
            .formatted(snippet.getId(), result.taskId(), changed, changed),
        LogContext.SNIPPET_ID,
        snippet.getId(),
        LogContext.TASK_ID,
        result.taskId(),
        LogContext.TASK_TYPE,
        TaskType.FORMAT);
  }
}
