package com.ingsis.snippets.tests.dto;

import com.ingsis.snippets.tests.model.SnippetTest;
import com.ingsis.snippets.tests.model.TestStatus;
import java.util.List;
import java.util.UUID;
import org.jspecify.annotations.Nullable;

/**
 * Vista de un test (§5). {@code lastError} es el motivo de la última corrida {@code FAILED} cuando
 * se conoce; si no, {@code null}.
 */
public record TestView(
    UUID id,
    String name,
    List<String> inputs,
    List<String> expectedOutputs,
    TestStatus lastStatus,
    @Nullable String lastError) {

  public static TestView of(SnippetTest test) {
    return new TestView(
        test.getId(),
        test.getName(),
        test.getInputs(),
        test.getExpectedOutputs(),
        test.getLastStatus(),
        test.getLastError());
  }
}
