package com.ingsis.snippets.metrics;

import java.util.Map;

/** Records custom events (New Relic Insights). Small seam so the reporter can be unit-tested. */
public interface MetricsRecorder {

  void recordEvent(String eventType, Map<String, Object> attributes);
}
