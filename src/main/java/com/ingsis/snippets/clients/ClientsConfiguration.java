package com.ingsis.snippets.clients;

import com.ingsis.snippets.clients.language.LanguageClient;
import com.ingsis.snippets.clients.language.RestLanguageClient;
import com.ingsis.snippets.clients.permission.PermissionClient;
import com.ingsis.snippets.clients.permission.RestPermissionClient;
import com.ingsis.snippets.common.requestid.RequestIdInterceptor;
import com.ingsis.snippets.metrics.MetricsRecorder;
import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.web.client.RestClient;

@Configuration(proxyBeanMethods = false)
@EnableConfigurationProperties({ServicesProperties.class, InternalAuthProperties.class})
public class ClientsConfiguration {

  /** Fails fast when {@code INTERNAL_API_TOKEN} is missing (unless internal auth is disabled). */
  @Bean
  public InternalToken internalToken(InternalAuthProperties properties) {
    return InternalToken.from(properties);
  }

  @Bean
  public DownstreamBreakers downstreamBreakers(
      ServicesProperties properties, MetricsRecorder recorder) {
    return new DownstreamBreakers(properties.circuitBreaker(), recorder);
  }

  @Bean
  public LanguageClient languageClient(
      RestClient.Builder builder,
      ServicesProperties properties,
      InternalToken token,
      DownstreamBreakers breakers) {
    return new RestLanguageClient(
        restClient(builder, properties.language(), properties, token, breakers.language()));
  }

  @Bean
  public PermissionClient permissionClient(
      RestClient.Builder builder,
      ServicesProperties properties,
      InternalToken token,
      DownstreamBreakers breakers) {
    return new RestPermissionClient(
        restClient(builder, properties.permission(), properties, token, breakers.permission()));
  }

  /**
   * A client for one downstream service: its own connect/read timeouts, X-Request-ID,
   * X-Internal-Token, the call log and, last (closest to the wire), the circuit breaker and GET
   * retry. The log goes before the breaker so it also records the calls the breaker rejects.
   */
  public static RestClient restClient(
      RestClient.Builder builder,
      ServicesProperties.Endpoint endpoint,
      ServicesProperties properties,
      InternalToken token,
      CircuitBreaker breaker) {
    SimpleClientHttpRequestFactory requestFactory = new SimpleClientHttpRequestFactory();
    requestFactory.setConnectTimeout(properties.connectTimeoutOf(endpoint));
    requestFactory.setReadTimeout(properties.readTimeoutOf(endpoint));
    return builder
        .clone()
        .baseUrl(endpoint.url())
        .requestFactory(requestFactory)
        .requestInterceptor(new RequestIdInterceptor())
        .requestInterceptor(token.interceptor())
        .requestInterceptor(new DownstreamLogInterceptor(breaker.getName()))
        .requestInterceptor(new ResilienceInterceptor(breaker, properties.retry()))
        .build();
  }
}
