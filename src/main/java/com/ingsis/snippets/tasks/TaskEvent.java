package com.ingsis.snippets.tasks;

import com.ingsis.snippets.common.requestid.RequestId;
import com.ingsis.snippets.snippet.model.Snippet;
import com.ingsis.snippets.tests.model.SnippetTest;
import java.util.List;
import java.util.UUID;
import org.jspecify.annotations.Nullable;

/**
 * Tarea que Snippets publica en {@code tasks:printscript} (contrato LANG-2 ↔ SNIP-3). {@code rules}
 * es la config como JSON en un string. {@code requestId} (opcional) es el {@code X-Request-ID} del
 * request que la originó, para correlacionar logs entre servicios; null si no hubo request.
 */
public record TaskEvent(
    UUID taskId,
    UUID snippetId,
    TaskType type,
    String language,
    String version,
    String content,
    String rules,
    List<String> inputs,
    List<String> expectedOutputs,
    String contentHash,
    @Nullable String requestId) {

  /**
   * Arma la tarea para el contenido actual del snippet ({@code content}, leído de {@code
   * SnippetStorage}), con un {@code taskId} nuevo.
   */
  public static TaskEvent of(Snippet snippet, String content, TaskType type, String rules) {
    return new TaskEvent(
        UUID.randomUUID(),
        snippet.getId(),
        type,
        snippet.getLanguage(),
        snippet.getVersion(),
        content,
        rules,
        List.of(),
        List.of(),
        ContentHash.sha256(content),
        RequestId.current());
  }

  /**
   * Tarea TEST: corre {@code test} (inputs y outputs esperados) contra el contenido del snippet.
   */
  public static TaskEvent forTest(Snippet snippet, String content, SnippetTest test) {
    return new TaskEvent(
        UUID.randomUUID(),
        snippet.getId(),
        TaskType.TEST,
        snippet.getLanguage(),
        snippet.getVersion(),
        content,
        "{}",
        List.copyOf(test.getInputs()),
        List.copyOf(test.getExpectedOutputs()),
        ContentHash.sha256(content),
        RequestId.current());
  }
}
