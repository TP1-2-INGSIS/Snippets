package com.ingsis.snippets.metrics;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.ingsis.snippets.tasks.TasksProperties;
import java.time.Duration;
import java.util.Map;
import java.util.Properties;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.data.redis.RedisSystemException;
import org.springframework.data.redis.connection.stream.PendingMessagesSummary;
import org.springframework.data.redis.core.RedisCallback;
import org.springframework.data.redis.core.StreamOperations;
import org.springframework.data.redis.core.StringRedisTemplate;

@SuppressWarnings({"unchecked", "rawtypes"})
class RedisSaturationReporterTest {

  private static final String TASKS = "tasks:printscript";
  private static final String RESULTS = "tasks:results";
  private static final String DEAD = "tasks:printscript:dead";

  private StringRedisTemplate redis;
  private StreamOperations streams;
  private MetricsRecorder recorder;
  private RedisSaturationReporter reporter;

  @BeforeEach
  void setUp() {
    redis = mock(StringRedisTemplate.class);
    streams = mock(StreamOperations.class);
    recorder = mock(MetricsRecorder.class);
    when(redis.opsForStream()).thenReturn(streams);
    TasksProperties props =
        new TasksProperties(
            TASKS,
            RESULTS,
            "snippet-service",
            Duration.ofMinutes(5),
            3,
            false,
            Duration.ofMillis(500),
            Duration.ofSeconds(60),
            Duration.ofSeconds(30),
            5,
            Duration.ofSeconds(2));
    reporter = new RedisSaturationReporter(redis, props, recorder, DEAD);
  }

  private void info(String used, String max) {
    Properties info = new Properties();
    info.setProperty("used_memory", used);
    info.setProperty("maxmemory", max);
    when(redis.execute(any(RedisCallback.class))).thenReturn(info);
  }

  private static PendingMessagesSummary summary(long total) {
    PendingMessagesSummary summary = mock(PendingMessagesSummary.class);
    when(summary.getTotalPendingMessages()).thenReturn(total);
    return summary;
  }

  private Map<String, Object> recorded() {
    ArgumentCaptor<Map<String, Object>> captor = ArgumentCaptor.forClass(Map.class);
    verify(recorder).recordEvent(eq("RedisSaturation"), captor.capture());
    return captor.getValue();
  }

  @Test
  void recordsAllAttributes() {
    info("500", "1000");
    when(streams.size(TASKS)).thenReturn(7L);
    when(streams.size(RESULTS)).thenReturn(3L);
    when(streams.size(DEAD)).thenReturn(9L);
    PendingMessagesSummary tasksPending = summary(4);
    PendingMessagesSummary resultsPending = summary(2);
    when(streams.pending(TASKS, "language-workers")).thenReturn(tasksPending);
    when(streams.pending(RESULTS, "snippet-service")).thenReturn(resultsPending);

    reporter.report();

    assertThat(recorded())
        .containsEntry("usedMemoryBytes", 500L)
        .containsEntry("maxMemoryBytes", 1000L)
        .containsEntry("memoryUsedRatio", 0.5)
        .containsEntry("tasksStreamLength", 7L)
        .containsEntry("resultsStreamLength", 3L)
        .containsEntry("deadLetterLength", 9L)
        .containsEntry("tasksPending", 4L)
        .containsEntry("resultsPending", 2L);
  }

  @Test
  void omitsRatioWhenMaxMemoryIsZero() {
    info("500", "0");
    when(streams.size(any())).thenReturn(0L);

    reporter.report();

    assertThat(recorded()).containsEntry("maxMemoryBytes", 0L).doesNotContainKey("memoryUsedRatio");
  }

  @Test
  void missingStreamAndGroupCountAsZero() {
    info("10", "100");
    when(streams.size(any())).thenReturn(null);
    when(streams.pending(TASKS, "language-workers"))
        .thenThrow(new RedisSystemException("NOGROUP No such key", new RuntimeException()));
    when(streams.pending(RESULTS, "snippet-service")).thenReturn(null);

    reporter.report();

    assertThat(recorded())
        .containsEntry("tasksStreamLength", 0L)
        .containsEntry("resultsStreamLength", 0L)
        .containsEntry("deadLetterLength", 0L)
        .containsEntry("tasksPending", 0L)
        .containsEntry("resultsPending", 0L);
  }

  @Test
  void redisErrorNeverThrowsAndRecoversAfterwards() {
    when(redis.execute(any(RedisCallback.class))).thenThrow(new IllegalStateException("down"));

    reporter.report();
    reporter.report();
    verify(recorder, never()).recordEvent(any(), any());

    info("1", "0");
    when(streams.size(any())).thenReturn(1L);
    reporter.report();
    verify(recorder, times(1)).recordEvent(eq("RedisSaturation"), any());
  }

  @Test
  void otherPendingErrorsAreReportedAsFailure() {
    info("1", "0");
    when(streams.size(any())).thenReturn(1L);
    when(streams.pending(any(), any(String.class))).thenThrow(new IllegalStateException("boom"));

    reporter.report();

    verify(recorder, never()).recordEvent(any(), any());
  }

  @Test
  void recorderFailureIsSwallowed() {
    info("1", "0");
    when(streams.size(any())).thenReturn(1L);
    doThrow(new IllegalStateException("nr")).when(recorder).recordEvent(any(), any());

    reporter.report();
  }
}
