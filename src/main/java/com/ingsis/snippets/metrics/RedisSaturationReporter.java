package com.ingsis.snippets.metrics;

import com.ingsis.snippets.tasks.TasksProperties;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Properties;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.data.redis.connection.stream.PendingMessagesSummary;
import org.springframework.data.redis.core.RedisCallback;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * Reports Redis saturation as one {@code RedisSaturation} custom event per run: memory, stream
 * lengths (tasks, results and the workers' dead-letter stream) and pending entries of the consumer
 * groups. Never throws: a failing run is logged (WARN once per failure streak, DEBUG afterwards)
 * and the next tick tries again.
 */
@Component
@ConditionalOnProperty(name = "redis.metrics.enabled", havingValue = "true", matchIfMissing = true)
public class RedisSaturationReporter {

  public static final String EVENT_TYPE = "RedisSaturation";

  static final String WORKERS_GROUP = "language-workers";

  private static final Logger log = LoggerFactory.getLogger(RedisSaturationReporter.class);

  private final StringRedisTemplate redis;

  private final TasksProperties properties;

  private final MetricsRecorder recorder;

  private final String deadLetterStream;

  private boolean failing;

  public RedisSaturationReporter(
      StringRedisTemplate redis,
      TasksProperties properties,
      MetricsRecorder recorder,
      @Value("${redis.metrics.dead-letter-stream:tasks:printscript:dead}")
          String deadLetterStream) {
    this.redis = redis;
    this.properties = properties;
    this.recorder = recorder;
    this.deadLetterStream = deadLetterStream;
  }

  @Scheduled(
      fixedDelayString = "${redis.metrics.interval:30s}",
      initialDelayString = "${redis.metrics.interval:30s}")
  public void report() {
    try {
      recorder.recordEvent(EVENT_TYPE, collect());
      failing = false;
    } catch (RuntimeException ex) {
      if (failing) {
        log.debug("Redis saturation report failed again", ex);
      } else {
        failing = true;
        log.warn("Redis saturation report failed; will retry on the next tick", ex);
      }
    }
  }

  Map<String, Object> collect() {
    Properties memory =
        redis.execute(
            (RedisCallback<Properties>) connection -> connection.serverCommands().info("memory"));
    long used = longValue(memory, "used_memory");
    long max = longValue(memory, "maxmemory");
    Map<String, Object> event = new LinkedHashMap<>();
    event.put("usedMemoryBytes", used);
    event.put("maxMemoryBytes", max);
    if (max > 0) {
      event.put("memoryUsedRatio", Math.min(1.0, (double) used / max));
    }
    event.put("tasksStreamLength", length(properties.stream()));
    event.put("resultsStreamLength", length(properties.resultsStream()));
    // Tasks the workers gave up on (XLEN; a missing stream is 0).
    event.put("deadLetterLength", length(deadLetterStream));
    event.put("tasksPending", pending(properties.stream(), WORKERS_GROUP));
    event.put("resultsPending", pending(properties.resultsStream(), properties.resultsGroup()));
    return event;
  }

  private static long longValue(Properties info, String key) {
    String value = info == null ? null : info.getProperty(key);
    return value == null || value.isBlank() ? 0L : Long.parseLong(value.trim());
  }

  private long length(String stream) {
    Long size = redis.opsForStream().size(stream);
    return size == null ? 0L : size;
  }

  /** XPENDING summary count; a missing stream or group (NOGROUP) counts as 0. */
  private long pending(String stream, String group) {
    try {
      PendingMessagesSummary summary = redis.opsForStream().pending(stream, group);
      return summary == null ? 0L : summary.getTotalPendingMessages();
    } catch (RuntimeException ex) {
      if (isNoGroup(ex)) {
        return 0L;
      }
      throw ex;
    }
  }

  private static boolean isNoGroup(Throwable ex) {
    for (Throwable t = ex; t != null; t = t.getCause()) {
      if (String.valueOf(t.getMessage()).contains("NOGROUP")) {
        return true;
      }
    }
    return false;
  }
}
