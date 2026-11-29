package com.ingsis.snippets.tests.service;

import com.ingsis.snippets.snippet.event.SnippetContentChanged;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;

/**
 * Cuando cambia el contenido de un snippet (US 16, D13) marca sus tests PENDING en la misma
 * transacción del {@code PUT} y encola una tarea TEST por test, que se publica recién después del
 * commit. El {@code PUT} no espera los resultados ni se ve afectado por ellos.
 */
@Component
class ContentChangedTestRunner {

  private final SnippetTestService tests;

  ContentChangedTestRunner(SnippetTestService tests) {
    this.tests = tests;
  }

  @EventListener
  void onContentChanged(SnippetContentChanged event) {
    tests.enqueueAll(event.snippetId());
  }
}
