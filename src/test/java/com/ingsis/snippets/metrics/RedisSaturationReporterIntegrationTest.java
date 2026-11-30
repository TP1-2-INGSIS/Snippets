package com.ingsis.snippets.metrics;

import static org.assertj.core.api.Assertions.assertThat;

import com.ingsis.snippets.TestcontainersConfiguration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;
import org.springframework.data.redis.connection.stream.Consumer;
import org.springframework.data.redis.connection.stream.ReadOffset;
import org.springframework.data.redis.connection.stream.StreamOffset;
import org.springframework.data.redis.connection.stream.StreamRecords;
import org.springframework.data.redis.core.StringRedisTemplate;

/** Real Redis: the reporter reads memory, stream lengths and pending counts. */
@SpringBootTest(
    properties = {
      "redis.metrics.enabled=true",
      "redis.metrics.interval=1h",
      "tasks.consumer-enabled=false",
      "tasks.reaper-interval=1h",
      "tasks.stream=metrics:tasks",
      "tasks.results-stream=metrics:results",
      "redis.metrics.dead-letter-stream=metrics:dead"
    })
@Import({TestcontainersConfiguration.class, RedisSaturationReporterIntegrationTest.Capture.class})
class RedisSaturationReporterIntegrationTest {

  static final List<Map<String, Object>> EVENTS = new ArrayList<>();

  @TestConfiguration
  static class Capture {
    @Bean
    @Primary
    MetricsRecorder capturingRecorder() {
      return (type, attrs) -> EVENTS.add(attrs);
    }
  }

  @Autowired private RedisSaturationReporter reporter;
  @Autowired private StringRedisTemplate redis;

  @Test
  void reportsRealRedisState() {
    reporter.report();
    Map<String, Object> empty = EVENTS.get(EVENTS.size() - 1);
    assertThat(empty)
        .containsEntry("tasksStreamLength", 0L)
        .containsEntry("deadLetterLength", 0L)
        .containsEntry("tasksPending", 0L)
        .containsEntry("resultsPending", 0L)
        .containsEntry("maxMemoryBytes", 0L)
        .doesNotContainKey("memoryUsedRatio");
    assertThat((Long) empty.get("usedMemoryBytes")).isPositive();

    for (int i = 0; i < 2; i++) {
      redis
          .opsForStream()
          .add(StreamRecords.string(Map.of("k", "v")).withStreamKey("metrics:tasks"));
    }
    redis
        .opsForStream()
        .add(
            StreamRecords.string(Map.of("originalId", "1-0", "reason", "boom"))
                .withStreamKey("metrics:dead"));
    redis.opsForStream().createGroup("metrics:tasks", ReadOffset.from("0"), "language-workers");
    redis
        .opsForStream()
        .read(
            Consumer.from("language-workers", "w1"),
            StreamOffset.create("metrics:tasks", ReadOffset.lastConsumed()));

    reporter.report();
    Map<String, Object> busy = EVENTS.get(EVENTS.size() - 1);
    assertThat(busy)
        .containsEntry("tasksStreamLength", 2L)
        .containsEntry("tasksPending", 2L)
        .containsEntry("deadLetterLength", 1L);
  }
}
