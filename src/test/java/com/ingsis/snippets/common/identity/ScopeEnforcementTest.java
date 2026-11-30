package com.ingsis.snippets.common.identity;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.urlPathEqualTo;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.github.tomakehurst.wiremock.WireMockServer;
import com.github.tomakehurst.wiremock.core.WireMockConfiguration;
import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.JWSHeader;
import com.nimbusds.jose.crypto.RSASSASigner;
import com.nimbusds.jose.jwk.JWKSet;
import com.nimbusds.jose.jwk.RSAKey;
import com.nimbusds.jose.jwk.gen.RSAKeyGenerator;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.SignedJWT;
import java.util.Date;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RestController;

/** Real Auth0-like tokens with {@code AUTH_SCOPES_MODE=enforce}. */
@WebMvcTest(
    controllers = IdentityProbeController.class,
    properties = {"auth.header-identity-enabled=true", "security.scopes.mode=enforce"})
@Import(ScopeEnforcementTest.WriteProbe.class)
class ScopeEnforcementTest {

  private static final String ISSUER = "https://tenant.example.auth0.com/";
  private static final String AUDIENCE = "https://snippet-searcher/api";

  private static WireMockServer jwks;
  private static RSAKey signingKey;

  @Autowired private MockMvc mvc;

  @BeforeAll
  static void startJwks() throws Exception {
    signingKey = new RSAKeyGenerator(2048).keyID("scope-key").generate();
    jwks = new WireMockServer(WireMockConfiguration.options().dynamicPort());
    jwks.start();
    jwks.stubFor(
        com.github.tomakehurst.wiremock.client.WireMock.get(urlPathEqualTo("/jwks.json"))
            .willReturn(
                aResponse()
                    .withHeader("Content-Type", "application/json")
                    .withBody(new JWKSet(signingKey.toPublicJWK()).toString())));
  }

  @AfterAll
  static void stopJwks() {
    jwks.stop();
  }

  @DynamicPropertySource
  static void authProperties(DynamicPropertyRegistry registry) {
    registry.add("auth.issuer-uri", () -> ISSUER);
    registry.add("auth.audience", () -> AUDIENCE);
    registry.add("auth.jwks-uri", () -> "http://localhost:" + jwks.port() + "/jwks.json");
  }

  private static String bearer(Map<String, Object> extraClaims) throws Exception {
    Date now = new Date();
    JWTClaimsSet.Builder claims =
        new JWTClaimsSet.Builder()
            .subject("auth0|usr_12345")
            .issuer(ISSUER)
            .audience(AUDIENCE)
            .issueTime(now)
            .expirationTime(new Date(now.getTime() + 600_000));
    extraClaims.forEach(claims::claim);
    SignedJWT jwt =
        new SignedJWT(
            new JWSHeader.Builder(JWSAlgorithm.RS256).keyID(signingKey.getKeyID()).build(),
            claims.build());
    jwt.sign(new RSASSASigner(signingKey));
    return "Bearer " + jwt.serialize();
  }

  @Test
  void readScopeAllowsReadsOnly() throws Exception {
    String reader = bearer(Map.of("scope", "openid read:snippets"));

    mvc.perform(get("/probe/me").header("Authorization", reader))
        .andExpect(status().isOk())
        .andExpect(content().string("auth0|usr_12345"));
    mvc.perform(post("/probe/write").header("Authorization", reader))
        .andExpect(status().isForbidden())
        .andExpect(jsonPath("$.error").value("FORBIDDEN"))
        .andExpect(jsonPath("$.message").value("Missing required scope: write:snippets"))
        .andExpect(jsonPath("$.details").isArray())
        .andExpect(
            header()
                .string(
                    "WWW-Authenticate",
                    "Bearer error=\"insufficient_scope\", scope=\"write:snippets\""));
  }

  @Test
  void auth0PermissionsClaimGrantsScopes() throws Exception {
    String writer = bearer(Map.of("permissions", List.of("read:snippets", "write:snippets")));

    mvc.perform(post("/probe/write").header("Authorization", writer)).andExpect(status().isOk());
    mvc.perform(get("/snippets/abc/run").header("Authorization", writer))
        .andExpect(status().isOk());
  }

  @Test
  void executionNeedsWriteEvenThoughTheHandshakeIsAGet() throws Exception {
    String reader = bearer(Map.of("permissions", List.of("read:snippets")));

    mvc.perform(get("/snippets/abc/run").header("Authorization", reader))
        .andExpect(status().isForbidden())
        .andExpect(jsonPath("$.message").value("Missing required scope: write:snippets"));
  }

  @Test
  void tokenWithoutScopesIsForbiddenButStillUnauthenticatedWithoutToken() throws Exception {
    mvc.perform(get("/probe/me").header("Authorization", bearer(Map.of())))
        .andExpect(status().isForbidden())
        .andExpect(jsonPath("$.message").value("Missing required scope: read:snippets"));
    mvc.perform(get("/probe/me"))
        .andExpect(status().isUnauthorized())
        .andExpect(jsonPath("$.error").value("UNAUTHENTICATED"));
  }

  @Test
  void headerIdentityKeepsWorkingWithoutScopes() throws Exception {
    mvc.perform(post("/probe/write").header("X-User-Id", "user-ana")).andExpect(status().isOk());
  }

  @RestController
  static class WriteProbe {

    @PostMapping("/probe/write")
    String write(CurrentUser user) {
      return user.id();
    }

    @GetMapping("/snippets/{id}/run")
    String run(CurrentUser user) {
      return user.id();
    }
  }
}
