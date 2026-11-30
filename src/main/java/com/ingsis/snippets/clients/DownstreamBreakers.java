package com.ingsis.snippets.clients;

import com.ingsis.snippets.metrics.MetricsRecorder;
import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import io.github.resilience4j.circuitbreaker.CircuitBreakerConfig;
import io.github.resilience4j.circuitbreaker.event.CircuitBreakerOnStateTransitionEvent;
import java.util.LinkedHashMap;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * One circuit breaker per downstream service (Language, Permission, Assets), shared by its HTTP
 * client and, for Language, by the WebSocket handshake. State transitions are logged and recorded
 * as a {@code CircuitBreakerStateChange} New Relic event.
 */
public final class DownstreamBreakers {

  public static final String LANGUAGE = "Language Service";
  public static final String PERMISSION = "Permission Service";
  public static final String ASSETS = "Assets Service";

  static final String EVENT_TYPE = "CircuitBreakerStateChange";

  private static final Logger log = LoggerFactory.getLogger(DownstreamBreakers.class);

  private final Map<String, CircuitBreaker> breakers = new LinkedHashMap<>();
  private final MetricsRecorder recorder;

  public DownstreamBreakers(ServicesProperties.BreakerSettings settings, MetricsRecorder recorder) {
    this.recorder = recorder;
    CircuitBreakerConfig config =
        CircuitBreakerConfig.custom()
            .slidingWindowType(CircuitBreakerConfig.SlidingWindowType.COUNT_BASED)
            .slidingWindowSize(settings.slidingWindowSize())
            .minimumNumberOfCalls(settings.minimumNumberOfCalls())
            .failureRateThreshold(settings.failureRateThreshold())
            .waitDurationInOpenState(settings.waitInOpenState())
            .permittedNumberOfCallsInHalfOpenState(settings.halfOpenCalls())
            .build();
    for (String service : new String[] {LANGUAGE, PERMISSION, ASSETS}) {
      CircuitBreaker breaker = CircuitBreaker.of(service, config);
      if (!settings.enabled()) {
        breaker.transitionToDisabledState();
      }
      breaker.getEventPublisher().onStateTransition(this::onTransition);
      breakers.put(service, breaker);
    }
    if (!settings.enabled()) {
      log.warn("Circuit breakers towards the downstream services are disabled");
    }
  }

  public CircuitBreaker language() {
    return breakers.get(LANGUAGE);
  }

  public CircuitBreaker permission() {
    return breakers.get(PERMISSION);
  }

  public CircuitBreaker assets() {
    return breakers.get(ASSETS);
  }

  private void onTransition(CircuitBreakerOnStateTransitionEvent event) {
    String service = event.getCircuitBreakerName();
    String from = event.getStateTransition().getFromState().name();
    String to = event.getStateTransition().getToState().name();
    if ("OPEN".equals(to)) {
      log.warn("Circuit breaker for {} is OPEN (was {}): failing fast with 503", service, from);
    } else {
      log.info("Circuit breaker for {}: {} -> {}", service, from, to);
    }
    try {
      recorder.recordEvent(
          EVENT_TYPE, Map.of("service", service, "fromState", from, "toState", to));
    } catch (RuntimeException ex) {
      log.debug("Could not record the circuit breaker transition", ex);
    }
  }
}
