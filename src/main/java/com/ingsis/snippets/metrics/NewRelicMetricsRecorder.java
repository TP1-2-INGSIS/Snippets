package com.ingsis.snippets.metrics;

import com.newrelic.api.agent.NewRelic;
import java.util.Map;
import org.springframework.stereotype.Component;

/** Sends events through the New Relic API; without the agent attached the calls are no-ops. */
@Component
public class NewRelicMetricsRecorder implements MetricsRecorder {

  @Override
  public void recordEvent(String eventType, Map<String, Object> attributes) {
    NewRelic.getAgent().getInsights().recordCustomEvent(eventType, attributes);
  }
}
