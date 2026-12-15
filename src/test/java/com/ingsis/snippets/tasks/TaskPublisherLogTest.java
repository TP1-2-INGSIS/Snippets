package com.ingsis.snippets.tasks;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import java.time.Duration;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.data.redis.connection.stream.MapRecord;
import org.springframework.data.redis.core.StreamOperations;
import org.springframework.data.redis.core.StringRedisTemplate;
import tools.jackson.databind.ObjectMapper;

/** {@code task.published}: ids and type only, after the XADD, and never on a failed publish. */
class TaskPublisherLogTest {

  private static final String SECRET = "println(\"TOP-SECRET-CONTENT\");";

  private final StringRedisTemplate redis = mock(StringRedisTemplate.class);
  private final StreamOperations<String, Object, Object> stream = streamOps();
  private final TaskPublisher publisher =
      new TaskPublisher(
          redis,
          new ObjectMapper(),
          new TasksProperties(
              "tasks:printscript",
              "tasks:results",
              "snippet-service",
              Duration.ofSeconds(1),
              3,
              true,
              Duration.ofSeconds(1),
              Duration.ofSeconds(1),
              Duration.ofSeconds(1),
              3,
              Duration.ofSeconds(1)));

  private ListAppender<ILoggingEvent> appender;
  private Logger root;
  private Level previousLevel;

  @SuppressWarnings("unchecked")
  private static StreamOperations<String, Object, Object> streamOps() {
    return mock(StreamOperations.class);
  }

  @BeforeEach
  void attach() {
    when(redis.opsForStream()).thenReturn(stream);
    root = (Logger) LoggerFactory.getLogger(Logger.ROOT_LOGGER_NAME);
    previousLevel = root.getLevel();
    root.setLevel(Level.DEBUG);
    appender = new ListAppender<>();
    appender.start();
    root.addAppender(appender);
    MDC.clear();
  }

  @AfterEach
  void detach() {
    root.detachAppender(appender);
    root.setLevel(previousLevel);
    MDC.clear();
  }

  private static TaskEvent event() {
    return new TaskEvent(
        UUID.randomUUID(),
        UUID.randomUUID(),
        TaskType.FORMAT,
        "printscript",
        "1.1",
        SECRET,
        "{\"secret-rule\":1}",
        List.of(),
        List.of(),
        "hash",
        "req-9");
  }

  private List<String> messages() {
    return appender.list.stream().map(ILoggingEvent::getFormattedMessage).toList();
  }

  @Test
  void aPublishedTaskIsLoggedWithIdsAndTypeOnly() {
    TaskEvent event = event();

    assertThat(publisher.publish(event)).isTrue();

    ILoggingEvent logged =
        appender.list.stream()
            .filter(e -> e.getFormattedMessage().startsWith("task.published"))
            .findFirst()
            .orElseThrow(() -> new AssertionError("task.published not logged: " + messages()));
    assertThat(logged.getLevel()).isEqualTo(Level.INFO);
    assertThat(logged.getFormattedMessage())
        .isEqualTo(
            "task.published taskId=%s snippetId=%s type=FORMAT stream=tasks:printscript"
                .formatted(event.taskId(), event.snippetId()));
    assertThat(logged.getMDCPropertyMap())
        .containsEntry("taskId", event.taskId().toString())
        .containsEntry("snippetId", event.snippetId().toString())
        .containsEntry("taskType", "FORMAT");
    assertThat(String.join("\n", messages()))
        .doesNotContain("TOP-SECRET")
        .doesNotContain("secret-rule");
    assertThat(MDC.getCopyOfContextMap()).isNullOrEmpty();
  }

  @Test
  void aFailedPublishOnlyWarnsAndLogsNoPublishedEvent() {
    when(stream.add(any(MapRecord.class))).thenThrow(new IllegalStateException("redis down"));

    assertThat(publisher.publish(event())).isFalse();

    assertThat(messages()).noneMatch(m -> m.startsWith("task.published"));
    assertThat(appender.list)
        .anyMatch(e ->
            e.getLevel() == Level.WARN
                && e.getFormattedMessage().startsWith("Could not publish task"));
  }
}
