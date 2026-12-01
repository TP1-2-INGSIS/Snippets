package com.ingsis.snippets.common.requestid;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.equalTo;
import static com.github.tomakehurst.wiremock.client.WireMock.get;
import static com.github.tomakehurst.wiremock.client.WireMock.getRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.urlEqualTo;
import static com.github.tomakehurst.wiremock.core.WireMockConfiguration.wireMockConfig;
import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.github.tomakehurst.wiremock.WireMockServer;
import com.ingsis.snippets.clients.ClientsConfiguration;
import com.ingsis.snippets.clients.InternalToken;
import com.ingsis.snippets.clients.ServicesProperties;
import com.ingsis.snippets.clients.WireMockClients;
import java.time.Duration;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.slf4j.MDC;
import org.springframework.http.ResponseEntity;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.client.RestClient;

class RequestIdTest {

  private static final WireMockServer DOWNSTREAM =
      new WireMockServer(wireMockConfig().dynamicPort());

  private static final AtomicReference<String> SEEN = new AtomicReference<>();

  @RestController
  static class Probe {
    @GetMapping("/probe")
    ResponseEntity<Void> probe() {
      SEEN.set(MDC.get(RequestId.MDC_KEY));
      return ResponseEntity.ok().build();
    }
  }

  private final MockMvc mvc =
      MockMvcBuilders.standaloneSetup(new Probe()).addFilters(new RequestIdFilter()).build();

  @BeforeAll
  static void start() {
    DOWNSTREAM.start();
  }

  @AfterAll
  static void stop() {
    DOWNSTREAM.stop();
  }

  @AfterEach
  void clean() {
    MDC.clear();
    SEEN.set(null);
  }

  @Test
  void keepsTheIncomingIdPutsItInTheMdcAndEchoesIt() throws Exception {
    mvc.perform(MockMvcRequestBuilders.get("/probe").header("X-Request-ID", "req-123.abc"))
        .andExpect(status().isOk())
        .andExpect(header().string("X-Request-ID", "req-123.abc"));
    assertThat(SEEN.get()).isEqualTo("req-123.abc");
    assertThat(MDC.get(RequestId.MDC_KEY)).isNull();
  }

  @Test
  void generatesAUuidWhenAbsent() throws Exception {
    String echoed =
        mvc.perform(MockMvcRequestBuilders.get("/probe"))
            .andReturn()
            .getResponse()
            .getHeader("X-Request-ID");
    assertThat(echoed).isNotNull();
    assertThat(UUID.fromString(echoed)).isNotNull();
    assertThat(SEEN.get()).isEqualTo(echoed);
  }

  @Test
  void acceptsOnlyIdsOfEightToSixtyFourSafeCharacters() {
    assertThat(RequestId.resolve("a".repeat(8))).isEqualTo("a".repeat(8));
    assertThat(RequestId.resolve("a".repeat(64))).isEqualTo("a".repeat(64));
    assertThat(RequestId.resolve("a".repeat(7))).isNotEqualTo("a".repeat(7));
    assertThat(RequestId.resolve("a".repeat(65))).isNotEqualTo("a".repeat(65));
    assertThat(RequestId.resolve(null)).hasSize(36);
  }

  @Test
  void replacesAMalformedIdInsteadOfLoggingIt() throws Exception {
    String echoed =
        mvc.perform(
                MockMvcRequestBuilders.get("/probe").header("X-Request-ID", "bad id with spaces"))
            .andReturn()
            .getResponse()
            .getHeader("X-Request-ID");
    assertThat(UUID.fromString(echoed)).isNotNull();
  }

  @Test
  void outboundCallsCarryTheCurrentId() {
    DOWNSTREAM.stubFor(get(urlEqualTo("/x")).willReturn(aResponse().withStatus(200)));
    ServicesProperties properties =
        WireMockClients.properties(DOWNSTREAM.baseUrl(), Duration.ofSeconds(2));
    RestClient client =
        ClientsConfiguration.restClient(
            RestClient.builder(),
            properties.permission(),
            properties,
            InternalToken.of(null),
            WireMockClients.breakers().permission());

    MDC.put(RequestId.MDC_KEY, "out-1");
    client.get().uri("/x").retrieve().toBodilessEntity();
    MDC.clear();
    client.get().uri("/x").retrieve().toBodilessEntity();

    DOWNSTREAM.verify(
        1, getRequestedFor(urlEqualTo("/x")).withHeader("X-Request-ID", equalTo("out-1")));
    DOWNSTREAM.verify(2, getRequestedFor(urlEqualTo("/x")));
  }
}
