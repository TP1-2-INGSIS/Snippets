package com.ingsis.snippets.common.identity;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.Test;
import org.springframework.security.oauth2.jwt.BadJwtException;

class SecurityConfigTest {

  @Test
  void failsFastWhenNoIdentitySourceIsConfigured() {
    assertThatThrownBy(() -> new SecurityConfig("", "", "", false, "report"))
        .isInstanceOf(IllegalStateException.class)
        .hasMessageContaining("AUTH0_ISSUER_URI")
        .hasMessageContaining("AUTH_HEADER_IDENTITY_ENABLED");
  }

  @Test
  void failsFastWhenOnlyHalfOfTheAuth0ConfigIsSet() {
    assertThatThrownBy(() -> new SecurityConfig("https://t.auth0.com/", "", "", true, "report"))
        .isInstanceOf(IllegalStateException.class);
  }

  @Test
  void headerOnlyModeStartsAndNeverAcceptsTokens() {
    SecurityConfig config = new SecurityConfig("", "", "", true, "report");
    assertThatThrownBy(() -> config.jwtDecoder().decode("a.b.c"))
        .isInstanceOf(BadJwtException.class);
  }

  @Test
  void jwtDecoderIsBuiltWithoutReachingAuth0() {
    SecurityConfig config =
        new SecurityConfig("https://unreachable.invalid/", "aud", "", false, "report");
    assertThat(config.jwtDecoder()).isNotNull();
  }

  @Test
  void unknownScopesModeFailsFast() {
    assertThatThrownBy(() -> new SecurityConfig("", "", "", true, "strict"))
        .isInstanceOf(IllegalStateException.class)
        .hasMessageContaining("AUTH_SCOPES_MODE");
  }

  @Test
  void scopesModeIsCaseInsensitiveAndDefaultsToReport() {
    assertThat(ScopesMode.parse(" Enforce ")).isEqualTo(ScopesMode.ENFORCE);
    assertThat(ScopesMode.parse("REPORT")).isEqualTo(ScopesMode.REPORT);
    assertThat(ScopesMode.parse("")).isEqualTo(ScopesMode.REPORT);
    assertThat(ScopesMode.parse(null)).isEqualTo(ScopesMode.REPORT);
  }

  @Test
  void jwksIsFetchedWithTimeouts() {
    org.springframework.http.client.ClientHttpRequestFactory factory =
        SecurityConfig.jwksRestOperations().getRequestFactory();
    assertThat(factory)
        .isInstanceOf(org.springframework.http.client.SimpleClientHttpRequestFactory.class)
        .extracting("connectTimeout", "readTimeout")
        .containsExactly(2_000, 5_000);
  }
}
