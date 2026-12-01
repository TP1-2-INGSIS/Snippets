package com.ingsis.snippets.snippet.storage;

import java.util.UUID;

/**
 * El contenido de un snippet se lee y escribe solo a través de esta interfaz (D06, §4.1): puede
 * vivir en la columna {@code content} ({@code SNIPPET_STORAGE=database}) o en el Assets service
 * ({@code assets}, D3).
 */
public interface SnippetStorage {

  /** Guarda el contenido de un snippet nuevo. La fila de metadata ya existe. */
  default void create(UUID snippetId, String content) {
    save(snippetId, content);
  }

  /** Reemplaza (o crea) el contenido de un snippet. */
  void save(UUID snippetId, String content);

  String get(UUID snippetId);

  /**
   * Borra el contenido. Idempotente. La fila de metadata la borra quien llama; en modo {@code
   * database} el contenido se va con ella.
   */
  void remove(UUID snippetId);

  /**
   * Guarda (upsert) el formateado del snippet. Es un derivado del original: una caché que se
   * regenera.
   */
  void saveFormatted(UUID snippetId, String formatted);

  /** El formateado guardado, o vacío si no hay. */
  java.util.Optional<String> getFormatted(UUID snippetId);

  /** Borra el formateado guardado. Idempotente. */
  void removeFormatted(UUID snippetId);
}
