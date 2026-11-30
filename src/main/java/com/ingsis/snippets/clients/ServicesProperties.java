package com.ingsis.snippets.clients;

import java.time.Duration;
import org.jspecify.annotations.Nullable;
import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * Where the downstream services live, how long to wait for them and how to protect against them
 * ({@code services.*}).
 *
 * @param connectTimeout default connect timeout for an endpoint without its own
 * @param readTimeout default read timeout for an endpoint without its own
 */
@ConfigurationProperties("services")
public record ServicesProperties(
    Endpoint language,
    Endpoint permission,
    Endpoint assets,
    @Nullable Duration connectTimeout,
    @Nullable Duration readTimeout,
    @Nullable BreakerSettings circuitBreaker,
    @Nullable RetrySettings retry) {

  static final Duration DEFAULT_CONNECT_TIMEOUT = Duration.ofSeconds(2);
  static final Duration DEFAULT_READ_TIMEOUT = Duration.ofSeconds(5);

  public ServicesProperties {
    circuitBreaker = circuitBreaker == null ? BreakerSettings.DEFAULTS : circuitBreaker;
    retry = retry == null ? RetrySettings.DEFAULTS : retry;
  }

  public Duration connectTimeoutOf(Endpoint endpoint) {
    return first(endpoint.connectTimeout(), connectTimeout, DEFAULT_CONNECT_TIMEOUT);
  }

  public Duration readTimeoutOf(Endpoint endpoint) {
    return first(endpoint.readTimeout(), readTimeout, DEFAULT_READ_TIMEOUT);
  }

  private static Duration first(
      @Nullable Duration own, @Nullable Duration shared, Duration fallback) {
    if (own != null) {
      return own;
    }
    return shared != null ? shared : fallback;
  }

  /** One downstream service; timeouts fall back to the shared ones when absent. */
  public record Endpoint(
      String url, @Nullable Duration connectTimeout, @Nullable Duration readTimeout) {}

  /**
   * Count-based circuit breaker, one per downstream service. Only connection errors, timeouts and
   * 5xx count as failures.
   *
   * @param failureRateThreshold percentage of failed calls in the window that opens the breaker
   * @param slidingWindowSize calls kept in the window
   * @param minimumNumberOfCalls calls needed before the rate is evaluated
   * @param waitInOpenState how long it fails fast before letting trial calls through
   * @param halfOpenCalls trial calls that decide whether it closes again
   */
  public record BreakerSettings(
      boolean enabled,
      int failureRateThreshold,
      int slidingWindowSize,
      int minimumNumberOfCalls,
      Duration waitInOpenState,
      int halfOpenCalls) {

    public static final BreakerSettings DEFAULTS =
        new BreakerSettings(true, 50, 10, 5, Duration.ofSeconds(30), 3);

    /** Missing or non-positive values (a partial override) fall back to the defaults. */
    public BreakerSettings {
      failureRateThreshold = failureRateThreshold > 0 ? failureRateThreshold : 50;
      slidingWindowSize = slidingWindowSize > 0 ? slidingWindowSize : 10;
      minimumNumberOfCalls = minimumNumberOfCalls > 0 ? minimumNumberOfCalls : 5;
      waitInOpenState =
          waitInOpenState != null && waitInOpenState.isPositive()
              ? waitInOpenState
              : Duration.ofSeconds(30);
      halfOpenCalls = halfOpenCalls > 0 ? halfOpenCalls : 3;
    }
  }

  /**
   * Retries of idempotent {@code GET}s when the connection is refused (a task restarting during a
   * rolling update). Timeouts and 5xx are never retried.
   *
   * @param getMaxAttempts total attempts, 1 = no retry
   * @param backoff wait before each retry
   */
  public record RetrySettings(int getMaxAttempts, Duration backoff) {

    public static final RetrySettings DEFAULTS = new RetrySettings(2, Duration.ofMillis(200));

    public RetrySettings {
      getMaxAttempts = Math.max(1, getMaxAttempts);
      backoff = backoff == null || backoff.isNegative() ? Duration.ofMillis(200) : backoff;
    }
  }
}
