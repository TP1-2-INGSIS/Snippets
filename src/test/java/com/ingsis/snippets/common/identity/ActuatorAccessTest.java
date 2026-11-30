package com.ingsis.snippets.common.identity;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * Security rules for {@code /actuator}: health is public, everything else is closed even for an
 * identified caller. The paths are served by a probe controller, so this checks the security chain
 * only (the real endpoints are covered by {@code HealthEndpointsIntegrationTest}).
 */
@WebMvcTest(IdentityProbeController.class)
@Import(ActuatorAccessTest.ActuatorProbe.class)
class ActuatorAccessTest {

  @Autowired private MockMvc mvc;

  @Test
  void healthPathsNeedNoIdentity() throws Exception {
    mvc.perform(get("/actuator/health")).andExpect(status().isOk());
    mvc.perform(get("/actuator/health/probe-group")).andExpect(status().isOk());
  }

  @Test
  void otherActuatorPathsAreUnauthenticatedWithoutIdentity() throws Exception {
    mvc.perform(get("/actuator/env"))
        .andExpect(status().isUnauthorized())
        .andExpect(jsonPath("$.error").value("UNAUTHENTICATED"));
    mvc.perform(get("/actuator")).andExpect(status().isUnauthorized());
  }

  @Test
  void otherActuatorPathsAreForbiddenEvenWithIdentity() throws Exception {
    mvc.perform(get("/actuator/env").header("X-User-Id", "user-ana"))
        .andExpect(status().isForbidden())
        .andExpect(jsonPath("$.error").value("FORBIDDEN"))
        .andExpect(jsonPath("$.details").isArray());
    mvc.perform(get("/actuator").header("X-User-Id", "user-ana")).andExpect(status().isForbidden());
  }

  @RestController
  static class ActuatorProbe {

    @GetMapping({"/actuator/health", "/actuator/health/probe-group"})
    String health() {
      return "{\"status\":\"UP\"}";
    }

    @GetMapping({"/actuator", "/actuator/env"})
    String closed() {
      return "closed";
    }
  }
}
