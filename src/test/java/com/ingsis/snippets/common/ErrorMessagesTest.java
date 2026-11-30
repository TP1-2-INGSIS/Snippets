package com.ingsis.snippets.common;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

class ErrorMessagesTest {

  @Test
  void blankIsNullAndTextIsStripped() {
    assertThat(ErrorMessages.clean(null)).isNull();
    assertThat(ErrorMessages.clean("   ")).isNull();
    assertThat(ErrorMessages.clean("  boom \n")).isEqualTo("boom");
  }

  @Test
  void longMessagesAreCut() {
    String cut = ErrorMessages.clean("x".repeat(5000));

    assertThat(cut).hasSize(ErrorMessages.MAX_LENGTH).endsWith("\u2026");
  }
}
