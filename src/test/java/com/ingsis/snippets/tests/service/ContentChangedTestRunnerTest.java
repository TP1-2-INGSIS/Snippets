package com.ingsis.snippets.tests.service;

import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;

import com.ingsis.snippets.snippet.event.SnippetContentChanged;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class ContentChangedTestRunnerTest {

  @Test
  void aContentChangeEnqueuesTheTestsOfTheSnippet() {
    SnippetTestService service = mock(SnippetTestService.class);
    UUID id = UUID.randomUUID();

    new ContentChangedTestRunner(service).onContentChanged(new SnippetContentChanged(id));

    verify(service).enqueueAll(id);
  }
}
