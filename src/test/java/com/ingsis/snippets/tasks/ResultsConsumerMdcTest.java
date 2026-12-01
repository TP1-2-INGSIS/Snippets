package com.ingsis.snippets.tasks;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.slf4j.MDC;
import org.springframework.data.redis.connection.stream.MapRecord;
import org.springframework.data.redis.connection.stream.ReadOffset;
import org.springframework.data.redis.connection.stream.RecordId;
import org.springframework.data.redis.connection.stream.StreamOffset;
import org.springframework.data.redis.connection.stream.StreamRecords;
import org.springframework.data.redis.core.StreamOperations;
import org.springframework.data.redis.core.StringRedisTemplate;
import tools.jackson.databind.ObjectMapper;

class ResultsConsumerMdcTest {

  @Test
  @SuppressWarnings({"unchecked", "rawtypes"})
  void idsAreInTheMdcWhileApplyingAndClearedAfterEachResult() {
    ObjectMapper mapper = new ObjectMapper();
    UUID snippetId = UUID.randomUUID();
    UUID taskId = UUID.randomUUID();
    String json =
        mapper.writeValueAsString(
            Map.of("taskId", taskId, "snippetId", snippetId, "type", "LINT", "success", true));
    MapRecord<String, Object, Object> record =
        StreamRecords.newRecord()
            .in("tasks:results")
            .withId(RecordId.of("1-0"))
            .ofMap(Map.<Object, Object>of("data", json));

    StringRedisTemplate redis = mock(StringRedisTemplate.class);
    StreamOperations ops = mock(StreamOperations.class);
    when(redis.opsForStream()).thenReturn(ops);
    when(ops.read(
            any(org.springframework.data.redis.connection.stream.Consumer.class),
            any(org.springframework.data.redis.connection.stream.StreamReadOptions.class),
            any(StreamOffset.class)))
        .thenAnswer(inv -> {
          StreamOffset<String> offset = (StreamOffset<String>) inv.getArgument(2);
          return offset.getOffset().equals(ReadOffset.from("0")) ? List.of(record) : List.of();
        });

    List<String> seen = new ArrayList<>();
    ResultProcessor processor = mock(ResultProcessor.class);
    when(processor.apply(any()))
        .thenAnswer(inv -> {
          seen.add(MDC.get("snippetId") + "/" + MDC.get("taskId") + "/" + MDC.get("taskType"));
          return true;
        });
    TasksProperties props =
        new TasksProperties(
            "tasks:printscript",
            "tasks:results",
            "snippet-service",
            Duration.ofSeconds(1),
            3,
            true,
            Duration.ofMillis(10),
            Duration.ofSeconds(1),
            Duration.ofHours(1),
            3,
            Duration.ofMillis(10));

    new ResultsConsumer(redis, mapper, processor, props).pollOnce();

    assertThat(seen).containsExactly(snippetId + "/" + taskId + "/LINT");
    assertThat(MDC.get("snippetId")).isNull();
    assertThat(MDC.get("taskId")).isNull();
    assertThat(MDC.get("taskType")).isNull();
  }
}
