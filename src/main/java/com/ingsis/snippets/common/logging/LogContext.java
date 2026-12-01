package com.ingsis.snippets.common.logging;

import java.util.ArrayList;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.MDC;

/**
 * Claves del MDC y utilidades para loguear eventos de negocio con los ids como atributos. Los
 * mensajes siguen la convención {@code <evento> clave=valor ...}. Nunca se loguea contenido de
 * snippets, tokens, reglas ni inputs/outputs de tests.
 */
public final class LogContext {

  public static final String USER_ID = "userId";
  public static final String SNIPPET_ID = "snippetId";
  public static final String TASK_ID = "taskId";
  public static final String TASK_TYPE = "taskType";

  private LogContext() {}

  /** Pone los pares clave/valor en el MDC hasta que se cierra el scope (restaura lo anterior). */
  public static Scope with(Object... keyValues) {
    List<String[]> previous = new ArrayList<>();
    for (int i = 0; i + 1 < keyValues.length; i += 2) {
      String key = String.valueOf(keyValues[i]);
      Object value = keyValues[i + 1];
      previous.add(new String[] {key, MDC.get(key)});
      if (value == null) {
        MDC.remove(key);
      } else {
        MDC.put(key, String.valueOf(value));
      }
    }
    return new Scope(previous);
  }

  /** Loguea un evento INFO con los pares clave/valor dados en el MDC solo durante el log. */
  public static void info(Logger log, String message, Object... mdc) {
    try (Scope ignored = with(mdc)) {
      log.info(message);
    }
  }

  /** Evento {@code test.run.finished}: resultado PASSED/FAILED de un test (sin inputs/outputs). */
  public static void logTestFinished(Logger log, Object snippetId, Object testId, boolean passed) {
    info(
        log,
        "test.run.finished snippetId=%s testId=%s result=%s"
            .formatted(snippetId, testId, passed ? "PASSED" : "FAILED"),
        SNIPPET_ID,
        snippetId);
  }

  /**
   * Evento {@code run.session.finished} de un WebSocket de ejecución. {@code attributes} son los
   * atributos de la sesión (usuario, snippet y request id puestos en el handshake).
   */
  public static void runSessionFinished(
      Logger log,
      java.util.Map<String, Object> attributes,
      String userKey,
      String snippetKey,
      String requestKey,
      int closeCode,
      long startNanos) {
    long durationMs = (System.nanoTime() - startNanos) / 1_000_000;
    Object snippetId = attributes.get(snippetKey);
    info(
        log,
        "run.session.finished snippetId=%s closeCode=%d durationMs=%d"
            .formatted(snippetId, closeCode, durationMs),
        SNIPPET_ID,
        snippetId,
        USER_ID,
        attributes.get(userKey),
        "requestId",
        attributes.get(requestKey));
  }

  /** Restaura el MDC al cerrarse. */
  public static final class Scope implements AutoCloseable {

    private final List<String[]> previous;

    private Scope(List<String[]> previous) {
      this.previous = previous;
    }

    @Override
    public void close() {
      for (String[] entry : previous) {
        if (entry[1] == null) {
          MDC.remove(entry[0]);
        } else {
          MDC.put(entry[0], entry[1]);
        }
      }
    }
  }
}
