package com.ingsis.snippets.clients;

import com.ingsis.snippets.common.error.ServiceUnavailableException;
import com.ingsis.snippets.common.logging.LogContext;
import java.io.IOException;
import java.util.Locale;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpRequest;
import org.springframework.http.client.ClientHttpRequestExecution;
import org.springframework.http.client.ClientHttpRequestInterceptor;
import org.springframework.http.client.ClientHttpResponse;

/**
 * Registra cada llamada HTTP de Snippets a Language, Permission y Assets: servicio, método, path,
 * status y duración. Va antes del {@link ResilienceInterceptor}, así también deja constancia del
 * 503 que corta el circuit breaker sin salir a la red.
 *
 * <p>Solo observa: la respuesta y las excepciones pasan tal cual, y un error al armar el log se
 * descarta. Nunca se loguea el query string (puede llevar texto del usuario), headers ni cuerpos,
 * así que el token interno y el contenido de los snippets no pueden aparecer.
 */
public final class DownstreamLogInterceptor implements ClientHttpRequestInterceptor {

  private static final Logger log = LoggerFactory.getLogger(DownstreamLogInterceptor.class);

  static final String SERVICE_KEY = "downstreamService";
  static final String STATUS_KEY = "downstreamStatus";

  private final String service;

  /**
   * {@code serviceName} es el nombre del breaker ("Language Service"); se loguea como "language".
   */
  public DownstreamLogInterceptor(String serviceName) {
    this.service = slug(serviceName);
  }

  @Override
  public ClientHttpResponse intercept(
      HttpRequest request, byte[] body, ClientHttpRequestExecution execution) throws IOException {
    long start = System.nanoTime();
    ClientHttpResponse response;
    try {
      response = execution.execute(request, body);
    } catch (ServiceUnavailableException ex) {
      logRejected(request, start);
      throw ex;
    } catch (IOException ex) {
      logFailed(request, ex, start);
      throw ex;
    }
    logCall(request, response, start);
    return response;
  }

  private void logCall(HttpRequest request, ClientHttpResponse response, long start) {
    try {
      int status = response.getStatusCode().value();
      String message =
          "downstream.call service=%s method=%s path=%s status=%d durationMs=%d"
              .formatted(service, request.getMethod(), path(request), status, millis(start));
      try (LogContext.Scope ignored = LogContext.with(SERVICE_KEY, service, STATUS_KEY, status)) {
        if (status >= 500) {
          log.warn(message);
        } else {
          log.info(message);
        }
      }
    } catch (Exception ex) {
      // Observar nunca puede romper la llamada.
    }
  }

  private void logFailed(HttpRequest request, IOException cause, long start) {
    try {
      String message =
          "downstream.failed service=%s method=%s path=%s error=%s durationMs=%d"
              .formatted(
                  service,
                  request.getMethod(),
                  path(request),
                  cause.getClass().getSimpleName(),
                  millis(start));
      try (LogContext.Scope ignored = LogContext.with(SERVICE_KEY, service)) {
        log.warn(message);
      }
    } catch (Exception ex) {
      // Observar nunca puede romper la llamada.
    }
  }

  private void logRejected(HttpRequest request, long start) {
    try {
      String message =
          "downstream.rejected service=%s method=%s path=%s reason=breaker-open durationMs=%d"
              .formatted(service, request.getMethod(), path(request), millis(start));
      try (LogContext.Scope ignored = LogContext.with(SERVICE_KEY, service)) {
        log.warn(message);
      }
    } catch (Exception ex) {
      // Observar nunca puede romper la llamada.
    }
  }

  private static String path(HttpRequest request) {
    return request.getURI().getPath();
  }

  private static long millis(long startNanos) {
    return (System.nanoTime() - startNanos) / 1_000_000;
  }

  private static String slug(String serviceName) {
    return serviceName.replace(" Service", "").trim().toLowerCase(Locale.ROOT).replace(' ', '-');
  }
}
