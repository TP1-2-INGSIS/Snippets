package com.ingsis.snippets.common;

import org.jspecify.annotations.Nullable;

/** Error messages that come from other services and get stored and shown to the user. */
public final class ErrorMessages {

  /** Longer messages are cut: they are for a person to read, not a log. */
  public static final int MAX_LENGTH = 2000;

  private ErrorMessages() {}

  /** Blank becomes {@code null}; longer than {@link #MAX_LENGTH} is cut with an ellipsis. */
  public static @Nullable String clean(@Nullable String message) {
    if (message == null || message.isBlank()) {
      return null;
    }
    String stripped = message.strip();
    return stripped.length() <= MAX_LENGTH
        ? stripped
        : stripped.substring(0, MAX_LENGTH - 1) + "\u2026";
  }
}
