package com.ingsis.snippets.common.identity;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.urlPathEqualTo;
import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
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
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.slf4j.MDC;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

/** {@code userId} is in the MDC while an authenticated handler runs, and never otherwise. */
@WebMvcTest(
    controllers = UserIdMdcTest.MdcProbe.class,
    properties = {"security.scopes.mode=report"})
@Import(UserIdMdcTest.MdcProbe.class)
class UserIdMdcTest {

  private static final String ISSUER = "https://tenant.example.auth0.com/";
  private static final String AUDIENCE = "https://snippet-searcher/api";
  private static final AtomicReference<String> SEEN = new AtomicReference<>("untouched");

  @RestController
  static class MdcProbe {
    @GetMapping("/probe/mdc")
    String mdc() {
      SEEN.set(MDC.get("userId"));
      return "ok";
    }
  }

  private static WireMockServer jwks;
  private static RSAKey signingKey;

  @Autowired private MockMvc mvc;

  @BeforeAll
  static void startJwks() throws Exception {
    signingKey = new RSAKeyGenerator(2048).keyID("mdc-key").generate();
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

  @BeforeEach
  void reset() {
    SEEN.set("untouched");
    MDC.clear();
  }

  private static String bearer() throws Exception {
    Date now = new Date();
    SignedJWT jwt =
        new SignedJWT(
            new JWSHeader.Builder(JWSAlgorithm.RS256).keyID(signingKey.getKeyID()).build(),
            new JWTClaimsSet.Builder()
                .subject("auth0|usr_12345")
                .issuer(ISSUER)
                .audience(AUDIENCE)
                .issueTime(now)
                .expirationTime(new Date(now.getTime() + 600_000))
                .build());
    jwt.sign(new RSASSASigner(signingKey));
    return "Bearer " + jwt.serialize();
  }

  @Test
  void authenticatedRequestHasTheUserIdInTheMdcAndItIsClearedAfterwards() throws Exception {
    mvc.perform(get("/probe/mdc").header("Authorization", bearer())).andExpect(status().isOk());

    assertThat(SEEN.get()).isEqualTo("auth0|usr_12345");
    assertThat(MDC.get("userId")).isNull();
  }

  @Test
  void unauthenticatedRequestNeverHasAUserId() throws Exception {
    mvc.perform(get("/probe/mdc")).andExpect(status().isUnauthorized());

    assertThat(SEEN.get()).isEqualTo("untouched");
    assertThat(MDC.get("userId")).isNull();
  }
}
