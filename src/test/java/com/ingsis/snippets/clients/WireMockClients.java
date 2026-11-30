package com.ingsis.snippets.clients;

import com.ingsis.snippets.clients.language.LanguageClient;
import com.ingsis.snippets.clients.permission.PermissionClient;
import java.time.Duration;
import org.springframework.web.client.RestClient;

/** Builds the real clients, through their real configuration, against a local URL. */
public final class WireMockClients {

  /** Test value sent as X-Internal-Token by the clients built here. */
  public static final String INTERNAL_TOKEN = "test-internal-token-0123456789abcdef";

  private static final InternalToken TOKEN = InternalToken.of(INTERNAL_TOKEN);

  private WireMockClients() {}

  public static LanguageClient language(String url, Duration readTimeout) {
    return new ClientsConfiguration()
        .languageClient(RestClient.builder(), properties(url, readTimeout), TOKEN, breakers());
  }

  public static PermissionClient permission(String url) {
    return new ClientsConfiguration()
        .permissionClient(
            RestClient.builder(), properties(url, Duration.ofSeconds(10)), TOKEN, breakers());
  }

  /** Fresh breakers with the production defaults, so tests don't share state. */
  public static DownstreamBreakers breakers() {
    return new DownstreamBreakers(
        ServicesProperties.BreakerSettings.DEFAULTS, (type, attributes) -> {});
  }

  /** Every service at {@code url}, connect timeout 1 s and the given read timeout. */
  public static ServicesProperties properties(String url, Duration readTimeout) {
    ServicesProperties.Endpoint endpoint = new ServicesProperties.Endpoint(url, null, null);
    return new ServicesProperties(
        endpoint, endpoint, endpoint, Duration.ofSeconds(1), readTimeout, null, null);
  }
}
