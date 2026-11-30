package com.ingsis.snippets.clients;

import com.ingsis.snippets.common.error.ServiceUnavailableException;
import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import java.io.IOException;
import java.net.ConnectException;
import java.time.Duration;
import java.util.concurrent.TimeUnit;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpRequest;
import org.springframework.http.client.ClientHttpRequestExecution;
import org.springframework.http.client.ClientHttpRequestInterceptor;
import org.springframework.http.client.ClientHttpResponse;

/**
 * Last interceptor of a downstream client: circuit breaker around the call, plus a retry of
 * idempotent {@code GET}s when the connection is refused.
 *
 * <ul>
 *   <li>Breaker open: {@link ServiceUnavailableException} (503) without touching the network.
 *   <li>Failures are connection errors, timeouts ({@link IOException}) and 5xx. A 4xx (including
 *       Language's 422 {@code INVALID_SOURCE}/{@code EXECUTION_TIMEOUT}) is the caller's problem
 *       and counts as a success.
 *   <li>Retry: only {@code GET}, only {@link ConnectException} (nothing was sent), at most {@code
 *       getMaxAttempts}, after {@code backoff}. Read timeouts and 5xx are not retried: they would
 *       multiply the latency the user waits for and the load on a struggling service.
 * </ul>
 */
public final class ResilienceInterceptor implements ClientHttpRequestInterceptor {

  private static final Logger log = LoggerFactory.getLogger(ResilienceInterceptor.class);

  private final CircuitBreaker breaker;
  private final ServicesProperties.RetrySettings retry;

  public ResilienceInterceptor(CircuitBreaker breaker, ServicesProperties.RetrySettings retry) {
    this.breaker = breaker;
    this.retry = retry;
  }

  @Override
  public ClientHttpResponse intercept(
      HttpRequest request, byte[] body, ClientHttpRequestExecution execution) throws IOException {
    if (!breaker.tryAcquirePermission()) {
      throw unavailable(breaker);
    }
    long start = System.nanoTime();
    ClientHttpResponse response;
    try {
      response = executeWithRetry(request, body, execution);
    } catch (IOException ex) {
      breaker.onError(System.nanoTime() - start, TimeUnit.NANOSECONDS, ex);
      throw ex;
    } catch (RuntimeException ex) {
      breaker.releasePermission();
      throw ex;
    }
    long elapsed = System.nanoTime() - start;
    int status = response.getStatusCode().value();
    if (status >= 500) {
      breaker.onError(
          elapsed,
          TimeUnit.NANOSECONDS,
          new IOException(breaker.getName() + " answered " + status));
    } else {
      breaker.onSuccess(elapsed, TimeUnit.NANOSECONDS);
    }
    return response;
  }

  /** The 503 for an open breaker. */
  public static ServiceUnavailableException unavailable(CircuitBreaker breaker) {
    return new ServiceUnavailableException(
        breaker.getName() + " is temporarily unavailable; try again in a few seconds");
  }

  private ClientHttpResponse executeWithRetry(
      HttpRequest request, byte[] body, ClientHttpRequestExecution execution) throws IOException {
    int attempt = 1;
    while (true) {
      try {
        return execution.execute(request, body);
      } catch (ConnectException ex) {
        if (!HttpMethod.GET.equals(request.getMethod()) || attempt >= retry.getMaxAttempts()) {
          throw ex;
        }
        log.info(
            "{} refused the connection for GET {} (attempt {}); retrying in {} ms",
            breaker.getName(),
            request.getURI().getPath(),
            attempt,
            retry.backoff().toMillis());
        attempt++;
        pause(retry.backoff(), ex);
      }
    }
  }

  private static void pause(Duration backoff, IOException cause) throws IOException {
    try {
      Thread.sleep(backoff.toMillis());
    } catch (InterruptedException interrupted) {
      Thread.currentThread().interrupt();
      throw cause;
    }
  }
}
