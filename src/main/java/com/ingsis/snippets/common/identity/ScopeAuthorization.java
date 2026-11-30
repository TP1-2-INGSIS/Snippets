package com.ingsis.snippets.common.identity;

import com.newrelic.api.agent.NewRelic;
import jakarta.servlet.http.HttpServletRequest;
import java.time.Clock;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.BiConsumer;
import java.util.function.Supplier;
import java.util.regex.Pattern;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.security.authentication.AuthenticationTrustResolver;
import org.springframework.security.authentication.AuthenticationTrustResolverImpl;
import org.springframework.security.authorization.AuthorizationDecision;
import org.springframework.security.authorization.AuthorizationManager;
import org.springframework.security.authorization.AuthorizationResult;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationConverter;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.security.web.access.intercept.RequestAuthorizationContext;

/**
 * Scope authorization for Auth0 access tokens.
 *
 * <ul>
 *   <li>{@code GET}/{@code HEAD} need {@code read:snippets}; {@code POST}/{@code PUT}/{@code
 *       PATCH}/{@code DELETE} need {@code write:snippets}.
 *   <li>Executing code (the run and test-run WebSockets, whose handshake is a {@code GET}, and the
 *       REST test run) needs {@code write:snippets}: it is an action, not a read.
 *   <li>Scopes come from the {@code scope} claim (space separated) and from the {@code permissions}
 *       claim (array, Auth0 RBAC).
 *   <li>{@link ScopesMode#ENFORCE}: a missing scope is a 403. {@link ScopesMode#REPORT}: the
 *       request goes on, one WARN per subject and scope is logged per {@link #WARN_INTERVAL} and
 *       the New Relic transaction gets a {@code missingScope} attribute.
 *   <li>Identities that are not a JWT ({@code X-User-Id}, tests/local only) are not checked.
 * </ul>
 */
final class ScopeAuthorization implements AuthorizationManager<RequestAuthorizationContext> {

  static final String READ = "read:snippets";
  static final String WRITE = "write:snippets";

  /** Request attribute with the scope that was missing, for the 403 body. */
  static final String MISSING_SCOPE_ATTRIBUTE = ScopeAuthorization.class.getName() + ".missing";

  static final Duration WARN_INTERVAL = Duration.ofHours(1);

  private static final int MAX_TRACKED = 10_000;

  private static final String AUTHORITY_PREFIX = "SCOPE_";

  private static final Pattern EXECUTION_PATH =
      Pattern.compile("^/snippets/[^/]+(?:/tests/[^/]+)?/run$");

  private static final Logger log = LoggerFactory.getLogger(ScopeAuthorization.class);

  private final ScopesMode mode;
  private final BiConsumer<String, String> transactionAttribute;
  private final Clock clock;
  private final AuthenticationTrustResolver trustResolver = new AuthenticationTrustResolverImpl();
  private final Map<String, Long> lastWarned = new ConcurrentHashMap<>();

  ScopeAuthorization(ScopesMode mode) {
    this(mode, ScopeAuthorization::addNewRelicAttribute, Clock.systemUTC());
  }

  ScopeAuthorization(
      ScopesMode mode, BiConsumer<String, String> transactionAttribute, Clock clock) {
    this.mode = mode;
    this.transactionAttribute = transactionAttribute;
    this.clock = clock;
  }

  ScopesMode mode() {
    return mode;
  }

  @Override
  public AuthorizationResult authorize(
      Supplier<? extends Authentication> authentication, RequestAuthorizationContext context) {
    Authentication auth = authentication.get();
    if (!trustResolver.isAuthenticated(auth)) {
      return new AuthorizationDecision(false);
    }
    if (!(auth instanceof JwtAuthenticationToken)) {
      return new AuthorizationDecision(true);
    }
    HttpServletRequest request = context.getRequest();
    String required = requiredScope(request);
    if (required == null || hasScope(auth, required)) {
      return new AuthorizationDecision(true);
    }
    if (mode == ScopesMode.ENFORCE) {
      request.setAttribute(MISSING_SCOPE_ATTRIBUTE, required);
      return new AuthorizationDecision(false);
    }
    report(auth.getName(), required, request);
    return new AuthorizationDecision(true);
  }

  /** The scope a request needs, or {@code null} when none (e.g. {@code OPTIONS}). */
  static @Nullable String requiredScope(HttpServletRequest request) {
    if (EXECUTION_PATH.matcher(request.getRequestURI()).matches()) {
      return WRITE;
    }
    return switch (request.getMethod().toUpperCase(Locale.ROOT)) {
      case "GET", "HEAD" -> READ;
      case "POST", "PUT", "PATCH", "DELETE" -> WRITE;
      default -> null;
    };
  }

  private static boolean hasScope(Authentication auth, String scope) {
    String authority = AUTHORITY_PREFIX + scope;
    for (GrantedAuthority granted : auth.getAuthorities()) {
      if (authority.equals(granted.getAuthority())) {
        return true;
      }
    }
    return false;
  }

  private void report(String subject, String scope, HttpServletRequest request) {
    try {
      transactionAttribute.accept("missingScope", scope);
    } catch (RuntimeException ex) {
      log.debug("Could not record the missing scope in New Relic", ex);
    }
    long now = clock.millis();
    String key = subject + '|' + scope;
    Long previous = lastWarned.get(key);
    if (previous != null && now - previous < WARN_INTERVAL.toMillis()) {
      return;
    }
    if (lastWarned.size() >= MAX_TRACKED) {
      lastWarned.values().removeIf(at -> now - at >= WARN_INTERVAL.toMillis());
      if (lastWarned.size() >= MAX_TRACKED) {
        lastWarned.clear();
      }
    }
    if (previous == null
        ? lastWarned.putIfAbsent(key, now) == null
        : lastWarned.replace(key, previous, now)) {
      log.warn(
          "Token of subject {} lacks scope {} (required by {} {}); allowed because"
              + " AUTH_SCOPES_MODE=report. Next warning for this pair in {} at the earliest",
          subject,
          scope,
          request.getMethod(),
          request.getRequestURI(),
          WARN_INTERVAL);
    }
  }

  private static void addNewRelicAttribute(String key, String value) {
    NewRelic.addCustomParameter(key, value);
  }

  /** Principal = {@code sub}; authorities = {@code SCOPE_<scope>} for every granted scope. */
  static JwtAuthenticationConverter jwtAuthenticationConverter() {
    JwtAuthenticationConverter converter = new JwtAuthenticationConverter();
    converter.setJwtGrantedAuthoritiesConverter(ScopeAuthorization::authorities);
    return converter;
  }

  static Collection<GrantedAuthority> authorities(Jwt jwt) {
    List<GrantedAuthority> authorities = new ArrayList<>();
    for (String scope : scopes(jwt)) {
      authorities.add(new SimpleGrantedAuthority(AUTHORITY_PREFIX + scope));
    }
    return authorities;
  }

  /** Union of {@code scope} (space separated, or a list) and {@code permissions} (Auth0 RBAC). */
  static Set<String> scopes(Jwt jwt) {
    Set<String> scopes = new LinkedHashSet<>();
    addAll(scopes, jwt.getClaims().get("scope"));
    addAll(scopes, jwt.getClaims().get("permissions"));
    return scopes;
  }

  private static void addAll(Set<String> target, @Nullable Object claim) {
    if (claim instanceof String text) {
      for (String part : text.trim().split("\\s+")) {
        if (!part.isEmpty()) {
          target.add(part);
        }
      }
    } else if (claim instanceof Collection<?> values) {
      for (Object value : values) {
        if (value != null && !value.toString().isBlank()) {
          target.add(value.toString().strip());
        }
      }
    }
  }
}
