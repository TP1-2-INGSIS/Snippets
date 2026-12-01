package com.ingsis.snippets.snippet.storage;

import com.ingsis.snippets.clients.DownstreamCalls;
import com.ingsis.snippets.common.error.DownstreamException;
import com.ingsis.snippets.snippet.model.Snippet;
import com.ingsis.snippets.snippet.repository.SnippetRepository;
import java.nio.charset.StandardCharsets;
import java.util.Optional;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.MediaType;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.client.HttpClientErrorException;
import org.springframework.web.client.RestClient;

/**
 * Modo {@code assets} (D3): el contenido vive en el Assets service, {@code /v1/assets/{snippetId}}
 * (POST crea y responde 409 si ya existe, PUT reemplaza, GET lee, DELETE borra). Un 409 al crear
 * (migración concurrente de otra instancia o huérfano de un intento anterior) se trata como "ya
 * subido": se hace PUT con el contenido que tenemos. Los errores de Assets siguen la convención de
 * downstream (D11): todo fallo es un {@link DownstreamException}.
 *
 * <p>Compatibilidad con filas viejas: si un GET da 404 pero la columna {@code content} todavía
 * tiene texto, se devuelve ese texto y se migra la fila (migración perezosa). Cuando se escribe a
 * Assets, la columna de esa fila queda en NULL.
 */
public class AssetSnippetStorage implements SnippetStorage {

  private static final Logger log = LoggerFactory.getLogger(AssetSnippetStorage.class);

  private static final String SERVICE = "Assets Service";

  private static final MediaType TEXT = new MediaType("text", "plain", StandardCharsets.UTF_8);

  private final RestClient client;

  private final SnippetRepository snippets;

  private final TransactionTemplate newTransaction;

  public AssetSnippetStorage(
      RestClient client, SnippetRepository snippets, PlatformTransactionManager transactions) {
    this.client = client;
    this.snippets = snippets;
    this.newTransaction = new TransactionTemplate(transactions);
    this.newTransaction.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
  }

  @Override
  public void create(UUID snippetId, String content) {
    upload(snippetId, content, true);
  }

  /** PUT, y deja en NULL la columna de la fila (en la transacción de quien llama). */
  @Override
  public void save(UUID snippetId, String content) {
    upload(snippetId, content, false);
    snippets.findById(snippetId).ifPresent(s -> s.setContent(null));
  }

  @Override
  public String get(UUID snippetId) {
    Optional<String> remote = fetch(snippetId);
    if (remote.isPresent()) {
      return remote.get();
    }
    String legacy = snippets.findById(snippetId).map(Snippet::getContent).orElse(null);
    if (legacy == null) {
      throw new DownstreamException(SERVICE + " has no content for snippet " + snippetId, null);
    }
    try {
      migrate(snippetId);
    } catch (RuntimeException ex) {
      log.warn(
          "Lazy migration of snippet {} to Assets failed; served from the column", snippetId, ex);
    }
    return legacy;
  }

  /**
   * Id con el que se guarda el formateado en Assets. Es un UUID v3 (por nombre) determinístico
   * derivado del id del snippet, así no hace falta guardarlo en la base. No puede chocar con los
   * ids de snippets, que son v4 (aleatorios), ni con el original del mismo snippet.
   */
  public static UUID formattedId(UUID snippetId) {
    return UUID.nameUUIDFromBytes(("formatted:" + snippetId).getBytes(StandardCharsets.UTF_8));
  }

  /** PUT (upsert) del formateado bajo su id derivado. */
  @Override
  public void saveFormatted(UUID snippetId, String formatted) {
    upload(formattedId(snippetId), formatted, false);
  }

  @Override
  public Optional<String> getFormatted(UUID snippetId) {
    return fetch(formattedId(snippetId));
  }

  @Override
  public void removeFormatted(UUID snippetId) {
    delete(formattedId(snippetId));
  }

  /**
   * Borra primero el formateado y después el original: si algo falla queda a lo sumo una caché
   * huérfana y el borrado se puede reintentar.
   */
  @Override
  public void remove(UUID snippetId) {
    delete(formattedId(snippetId));
    delete(snippetId);
  }

  private void delete(UUID assetId) {
    DownstreamCalls.call(
        SERVICE,
        () -> {
          try {
            client.delete().uri("/v1/assets/{id}", assetId).retrieve().toBodilessEntity();
            return Boolean.TRUE;
          } catch (HttpClientErrorException.NotFound notFound) {
            return Boolean.TRUE; // ya no estaba: idempotente
          }
        },
        error -> null);
  }

  /**
   * Mueve el contenido de la columna a Assets y deja la columna en NULL, en una transacción propia.
   * Si Assets ya tiene el contenido, gana Assets (no se pisa con un valor viejo).
   *
   * @return si la fila tenía contenido en la columna
   */
  public boolean migrate(UUID snippetId) {
    return Boolean.TRUE.equals(
        newTransaction.execute(status -> {
          Snippet snippet = snippets.findById(snippetId).orElse(null);
          String content = snippet == null ? null : snippet.getContent();
          if (content == null) {
            return false;
          }
          if (fetch(snippetId).isEmpty()) {
            upload(snippetId, content, true);
          }
          snippet.setContent(null);
          return true;
        }));
  }

  private Optional<String> fetch(UUID snippetId) {
    return DownstreamCalls.call(
        SERVICE,
        () -> {
          try {
            byte[] body =
                client.get().uri("/v1/assets/{id}", snippetId).retrieve().body(byte[].class);
            return Optional.of(
                new String(body == null ? new byte[0] : body, StandardCharsets.UTF_8));
          } catch (HttpClientErrorException.NotFound notFound) {
            return Optional.<String>empty();
          }
        },
        error -> null);
  }

  private void put(UUID snippetId, byte[] bytes) {
    client
        .put()
        .uri("/v1/assets/{id}", snippetId)
        .contentType(TEXT)
        .body(bytes)
        .retrieve()
        .toBodilessEntity();
  }

  private void upload(UUID snippetId, String content, boolean create) {
    DownstreamCalls.call(
        SERVICE,
        () -> {
          byte[] bytes = content.getBytes(StandardCharsets.UTF_8);
          if (!create) {
            put(snippetId, bytes);
            return Boolean.TRUE;
          }
          try {
            client
                .post()
                .uri("/v1/assets/{id}", snippetId)
                .contentType(TEXT)
                .body(bytes)
                .retrieve()
                .toBodilessEntity();
          } catch (HttpClientErrorException.Conflict conflict) {
            // Assets already has a record for this id (a concurrent migration on another
            // instance, or an orphan from an earlier attempt). What we hold is the source of
            // truth, so overwrite it instead of failing.
            log.info("Assets already had snippet {}; replacing its content with PUT", snippetId);
            put(snippetId, bytes);
          }
          return Boolean.TRUE;
        },
        error -> null);
  }
}
