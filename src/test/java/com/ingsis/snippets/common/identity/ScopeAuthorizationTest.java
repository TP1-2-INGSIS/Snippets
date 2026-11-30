package com.ingsis.snippets.common.identity;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.security.authentication.AnonymousAuthenticationToken;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.authority.AuthorityUtils;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.web.access.intercept.RequestAuthorizationContext;

@ExtendWith(OutputCaptureExtension.class)
class ScopeAuthorizationTest {

  private final List<String> attributes = new ArrayList<>();

  private final MutableClock clock = new MutableClock();

  private ScopeAuthorization manager(ScopesMode mode) {
    return new ScopeAuthorization(mode, (k, v) -> attributes.add(k + "=" + v), clock);
  }

  private static Jwt jwt(Map<String, Object> claims) {
    Jwt.Builder builder = Jwt.withTokenValue("t").header("alg", "RS256").subject("auth0|ana");
    claims.forEach(builder::claim);
    return builder.build();
  }

  private static Authentication token(Map<String, Object> claims) {
    return ScopeAuthorization.jwtAuthenticationConverter().convert(jwt(claims));
  }

  private static RequestAuthorizationContext request(String method, String uri) {
    return new RequestAuthorizationContext(new MockHttpServletRequest(method, uri));
  }

  private static boolean granted(
      ScopeAuthorization manager, Authentication auth, RequestAuthorizationContext context) {
    return manager.authorize(() -> auth, context).isGranted();
  }

  @Test
  void requiredScopeFollowsTheMethodAndExecutionNeedsWrite() {
    assertThat(ScopeAuthorization.requiredScope(new MockHttpServletRequest("GET", "/snippets")))
        .isEqualTo("read:snippets");
    assertThat(ScopeAuthorization.requiredScope(new MockHttpServletRequest("HEAD", "/snippets")))
        .isEqualTo("read:snippets");
    for (String method : List.of("POST", "PUT", "PATCH", "DELETE")) {
      assertThat(ScopeAuthorization.requiredScope(new MockHttpServletRequest(method, "/x")))
          .isEqualTo("write:snippets");
    }
    assertThat(ScopeAuthorization.requiredScope(new MockHttpServletRequest("OPTIONS", "/x")))
        .isNull();
    assertThat(
            ScopeAuthorization.requiredScope(new MockHttpServletRequest("GET", "/snippets/1/run")))
        .isEqualTo("write:snippets");
    assertThat(
            ScopeAuthorization.requiredScope(
                new MockHttpServletRequest("GET", "/snippets/1/tests/2/run")))
        .isEqualTo("write:snippets");
  }

  @Test
  void scopesComeFromTheScopeClaimAndAuth0Permissions() {
    Jwt jwt =
        jwt(
            Map.of(
                "scope",
                " openid  read:snippets ",
                "permissions",
                List.of("write:snippets", "read:snippets", " ")));

    assertThat(ScopeAuthorization.scopes(jwt))
        .containsExactly("openid", "read:snippets", "write:snippets");
    assertThat(ScopeAuthorization.authorities(jwt))
        .extracting(Object::toString)
        .contains("SCOPE_read:snippets", "SCOPE_write:snippets");
    assertThat(ScopeAuthorization.scopes(jwt(Map.of("scope", List.of("read:snippets")))))
        .containsExactly("read:snippets");
    assertThat(ScopeAuthorization.scopes(jwt(Map.of("aud", "x")))).isEmpty();
  }

  @Test
  void enforceDeniesAMissingScopeAndRemembersWhichOne() {
    ScopeAuthorization manager = manager(ScopesMode.ENFORCE);
    Authentication reader = token(Map.of("scope", "read:snippets"));
    RequestAuthorizationContext write = request("POST", "/snippets");

    assertThat(granted(manager, reader, request("GET", "/snippets"))).isTrue();
    assertThat(granted(manager, reader, write)).isFalse();
    assertThat(write.getRequest().getAttribute(ScopeAuthorization.MISSING_SCOPE_ATTRIBUTE))
        .isEqualTo("write:snippets");
    assertThat(attributes).isEmpty();
  }

  @Test
  void reportAllowsButWarnsOncePerSubjectAndScopeAndRecordsTheAttribute(CapturedOutput output) {
    ScopeAuthorization manager = manager(ScopesMode.REPORT);
    Authentication none = token(Map.of("scope", "openid"));

    assertThat(granted(manager, none, request("GET", "/snippets"))).isTrue();
    assertThat(granted(manager, none, request("GET", "/snippets/1"))).isTrue();
    assertThat(granted(manager, none, request("PUT", "/snippets/1"))).isTrue();

    assertThat(attributes)
        .containsExactly(
            "missingScope=read:snippets",
            "missingScope=read:snippets",
            "missingScope=write:snippets");
    assertThat(countWarnings(output, "read:snippets")).isEqualTo(1);
    assertThat(countWarnings(output, "write:snippets")).isEqualTo(1);

    clock.advanceMillis(ScopeAuthorization.WARN_INTERVAL.toMillis());
    manager.authorize(() -> none, request("GET", "/snippets"));
    assertThat(countWarnings(output, "read:snippets")).isEqualTo(2);
  }

  @Test
  void aBrokenNewRelicAttributeNeverBlocksTheRequest() {
    ScopeAuthorization manager =
        new ScopeAuthorization(
            ScopesMode.REPORT,
            (k, v) -> {
              throw new IllegalStateException("agent");
            },
            clock);

    assertThat(granted(manager, token(Map.of()), request("GET", "/snippets"))).isTrue();
  }

  @Test
  void headerIdentityIsNotCheckedAndAnonymousIsDenied() {
    ScopeAuthorization manager = manager(ScopesMode.ENFORCE);
    Authentication header =
        UsernamePasswordAuthenticationToken.authenticated(
            "user-ana", null, AuthorityUtils.NO_AUTHORITIES);
    Authentication anonymous =
        new AnonymousAuthenticationToken(
            "k", "anonymousUser", AuthorityUtils.createAuthorityList("ROLE_ANONYMOUS"));

    assertThat(granted(manager, header, request("DELETE", "/snippets/1"))).isTrue();
    assertThat(granted(manager, anonymous, request("GET", "/snippets"))).isFalse();
    assertThat(granted(manager, null, request("GET", "/snippets"))).isFalse();
  }

  private static long countWarnings(CapturedOutput output, String scope) {
    return output
        .getOut()
        .lines()
        .filter(l -> l.contains("WARN") && l.contains("lacks scope " + scope))
        .count();
  }

  private static final class MutableClock extends Clock {

    private Instant now = Instant.parse("2026-01-01T00:00:00Z");

    void advanceMillis(long millis) {
      now = now.plusMillis(millis);
    }

    @Override
    public ZoneOffset getZone() {
      return ZoneOffset.UTC;
    }

    @Override
    public Clock withZone(java.time.ZoneId zone) {
      return this;
    }

    @Override
    public Instant instant() {
      return now;
    }
  }
}
