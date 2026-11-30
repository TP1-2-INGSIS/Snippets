package com.ingsis.snippets;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.health.actuate.endpoint.HealthEndpointGroup;
import org.springframework.boot.health.actuate.endpoint.HealthEndpointGroups;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.test.web.servlet.MockMvc;

/** Actuator health with real Postgres and Redis: probes are public and show no details. */
@SpringBootTest
@AutoConfigureMockMvc
@Import(TestcontainersConfiguration.class)
class HealthEndpointsIntegrationTest {

  @Autowired private MockMvc mvc;

  @Autowired private HealthEndpointGroups groups;

  @Test
  void livenessAndReadinessArePublicAndUpWithoutDetails() throws Exception {
    for (String path :
        new String[] {
          "/actuator/health", "/actuator/health/liveness", "/actuator/health/readiness"
        }) {
      mvc.perform(get(path))
          .andExpect(status().isOk())
          .andExpect(jsonPath("$.status").value("UP"))
          .andExpect(jsonPath("$.components").doesNotExist())
          .andExpect(jsonPath("$.details").doesNotExist());
    }
  }

  @Test
  void readinessIsTheDatabaseAndRedisButLivenessIsOnlyTheProcess() {
    HealthEndpointGroup readiness = groups.get("readiness");
    assertThat(readiness.isMember("readinessState")).isTrue();
    assertThat(readiness.isMember("db")).isTrue();
    assertThat(readiness.isMember("redis")).isTrue();
    assertThat(readiness.isMember("diskSpace")).isFalse();

    HealthEndpointGroup liveness = groups.get("liveness");
    assertThat(liveness.isMember("livenessState")).isTrue();
    assertThat(liveness.isMember("db")).isFalse();
    assertThat(liveness.isMember("redis")).isFalse();
  }

  @Test
  void otherActuatorEndpointsAreNotReachable() throws Exception {
    mvc.perform(get("/actuator/env")).andExpect(status().isUnauthorized());
    mvc.perform(get("/actuator/info")).andExpect(status().isUnauthorized());
    mvc.perform(get("/actuator")).andExpect(status().isUnauthorized());
    mvc.perform(get("/actuator/env").header("X-User-Id", "user-ana"))
        .andExpect(status().isForbidden());
    mvc.perform(get("/actuator/metrics").header("X-User-Id", "user-ana"))
        .andExpect(status().isForbidden());
  }
}
