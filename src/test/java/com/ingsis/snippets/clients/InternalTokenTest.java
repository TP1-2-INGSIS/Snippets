package com.ingsis.snippets.clients;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.http.HttpHeaders;

@ExtendWith(OutputCaptureExtension.class)
class InternalTokenTest {

  private static final String SECRET = "s3cr3t-value-that-is-long-enough-0123456789";

  @Test
  void blankTokenFailsFastWhenEnabled() {
    assertThatThrownBy(() -> InternalToken.from(new InternalAuthProperties("true", "  ")))
        .isInstanceOf(IllegalStateException.class)
        .hasMessageContaining("INTERNAL_API_TOKEN")
        .hasMessageContaining("INTERNAL_AUTH_ENABLED=false");
    assertThatThrownBy(() -> InternalToken.from(new InternalAuthProperties("TRUE", null)))
        .isInstanceOf(IllegalStateException.class);
  }

  @Test
  void enabledAcceptsOnlyTrueOrFalse() {
    for (String bad : new String[] {"0", "no", "yes", "ture", ""}) {
      assertThatThrownBy(() -> InternalToken.from(new InternalAuthProperties(bad, SECRET)))
          .isInstanceOf(IllegalStateException.class)
          .hasMessageContaining("INTERNAL_AUTH_ENABLED");
    }
  }

  @Test
  void enabledTokenIsSentAndNeverPrinted(CapturedOutput output) {
    InternalToken token = InternalToken.from(new InternalAuthProperties("true", " " + SECRET));
    HttpHeaders headers = new HttpHeaders();

    token.applyTo(headers);

    assertThat(headers.getFirst(InternalToken.HEADER)).isEqualTo(SECRET);
    assertThat(token).hasToString("InternalToken[***]");
    assertThat(new InternalAuthProperties("true", SECRET).toString()).doesNotContain(SECRET);
    assertThat(output.getAll()).doesNotContain(SECRET);
  }

  @Test
  void shortTokenOnlyWarns(CapturedOutput output) {
    InternalToken token = InternalToken.from(new InternalAuthProperties("true", "short"));

    assertThat(token.isPresent()).isTrue();
    assertThat(output.getOut()).contains("shorter than 32").doesNotContain("short\n");
  }

  @Test
  void disabledWarnsAndSendsNothingWithoutToken(CapturedOutput output) {
    InternalToken token = InternalToken.from(new InternalAuthProperties("False", ""));
    HttpHeaders headers = new HttpHeaders();

    token.applyTo(headers);

    assertThat(token.isPresent()).isFalse();
    assertThat(headers.containsHeader(InternalToken.HEADER)).isFalse();
    assertThat(token).hasToString("InternalToken[none]");
    assertThat(output.getOut()).contains("WARN").contains("INTERNAL_AUTH_ENABLED=false");
  }

  @Test
  void disabledStillSendsAConfiguredToken() {
    InternalToken token = InternalToken.from(new InternalAuthProperties("false", SECRET));
    HttpHeaders headers = new HttpHeaders();

    token.applyTo(headers);

    assertThat(headers.getFirst(InternalToken.HEADER)).isEqualTo(SECRET);
  }
}
