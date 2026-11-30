package com.ingsis.snippets.common.identity;

import java.util.Locale;

/** What happens when an access token lacks the scope a request needs ({@code AUTH_SCOPES_MODE}). */
enum ScopesMode {
  /** 403 {@code FORBIDDEN}. */
  ENFORCE,
  /** Allowed, but logged (WARN, rate limited) and recorded in New Relic. The default. */
  REPORT;

  static ScopesMode parse(String value) {
    String normalized = value == null ? "" : value.strip().toUpperCase(Locale.ROOT);
    if (normalized.isEmpty()) {
      return REPORT;
    }
    try {
      return valueOf(normalized);
    } catch (IllegalArgumentException ex) {
      throw new IllegalStateException(
          "AUTH_SCOPES_MODE must be 'enforce' or 'report', was '" + value + "'", ex);
    }
  }
}
