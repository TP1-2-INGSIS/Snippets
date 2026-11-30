package com.ingsis.snippets.clients;

import org.jspecify.annotations.Nullable;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * Shared secret that snippet-service sends to Permission, Language and Assets ({@code
 * internal-auth.*}).
 *
 * @param enabled {@code INTERNAL_AUTH_ENABLED}; {@code false} only for tests and local compose
 * @param token {@code INTERNAL_API_TOKEN}; required when enabled
 */
@ConfigurationProperties("internal-auth")
public record InternalAuthProperties(@DefaultValue("true") String enabled, @Nullable String token) {

  /**
   * Strict: only {@code true} or {@code false} (any case). Anything else ({@code 0}, {@code no}, a
   * typo) stops the application instead of silently picking a side.
   */
  public boolean isEnabled() {
    String value = enabled == null ? "" : enabled.strip();
    if ("true".equalsIgnoreCase(value)) {
      return true;
    }
    if ("false".equalsIgnoreCase(value)) {
      return false;
    }
    throw new IllegalStateException(
        "INTERNAL_AUTH_ENABLED must be 'true' or 'false', was '" + enabled + "'");
  }

  @Override
  public String toString() {
    return "InternalAuthProperties[enabled=" + enabled + ", token=***]";
  }
}
