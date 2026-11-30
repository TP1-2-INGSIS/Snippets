package com.ingsis.snippets.clients;

import com.ingsis.snippets.clients.language.LanguageClient;
import com.ingsis.snippets.clients.language.RestLanguageClient;
import com.ingsis.snippets.clients.permission.PermissionClient;
import com.ingsis.snippets.clients.permission.RestPermissionClient;
import com.ingsis.snippets.common.requestid.RequestIdInterceptor;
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
  public LanguageClient languageClient(
      RestClient.Builder builder, ServicesProperties properties, InternalToken token) {
    return new RestLanguageClient(restClient(builder, properties.language(), properties, token));
  }

  @Bean
  public PermissionClient permissionClient(
      RestClient.Builder builder, ServicesProperties properties, InternalToken token) {
    return new RestPermissionClient(
        restClient(builder, properties.permission(), properties, token));
  }

  /** A client for one downstream service: timeouts, X-Request-ID and X-Internal-Token. */
  public static RestClient restClient(
      RestClient.Builder builder,
      ServicesProperties.Endpoint endpoint,
      ServicesProperties properties,
      InternalToken token) {
    SimpleClientHttpRequestFactory requestFactory = new SimpleClientHttpRequestFactory();
    requestFactory.setConnectTimeout(properties.connectTimeout());
    requestFactory.setReadTimeout(properties.readTimeout());
    return builder
        .clone()
        .baseUrl(endpoint.url())
        .requestFactory(requestFactory)
        .requestInterceptor(new RequestIdInterceptor())
        .requestInterceptor(token.interceptor())
        .build();
  }
}
