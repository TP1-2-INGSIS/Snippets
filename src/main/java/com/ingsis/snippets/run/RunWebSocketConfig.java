package com.ingsis.snippets.run;

import com.ingsis.snippets.common.requestid.RequestId;
import java.util.Map;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.springframework.beans.factory.config.BeanPostProcessor;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.tomcat.servlet.TomcatServletWebServerFactory;
import org.springframework.boot.web.server.WebServerFactoryCustomizer;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.server.ServerHttpRequest;
import org.springframework.http.server.ServerHttpResponse;
import org.springframework.security.authentication.AnonymousAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.socket.WebSocketHandler;
import org.springframework.web.socket.config.annotation.EnableWebSocket;
import org.springframework.web.socket.config.annotation.ServletWebSocketHandlerRegistry;
import org.springframework.web.socket.config.annotation.WebSocketConfigurer;
import org.springframework.web.socket.config.annotation.WebSocketHandlerRegistry;
import org.springframework.web.socket.server.HandshakeInterceptor;
import org.springframework.web.socket.server.support.WebSocketHandlerMapping;

/**
 * Registers {@code /snippets/{id}/run} and {@code /snippets/{id}/tests/{testId}/run}. Identity was
 * already resolved by Spring Security.
 */
@Configuration(proxyBeanMethods = false)
@EnableWebSocket
@EnableConfigurationProperties(RunProperties.class)
class RunWebSocketConfig implements WebSocketConfigurer {

  static final String PATH = "/snippets/{id}/run";
  static final String TEST_PATH = "/snippets/{id}/tests/{testId}/run";
  static final String ATTR_USER = "run.userId";
  static final String ATTR_SNIPPET = "run.snippetId";
  static final String ATTR_TEST = "run.testId";
  static final String ATTR_REQUEST_ID = "run.requestId";

  private static final Pattern PATH_REGEX = Pattern.compile("^/snippets/([^/]+)/run$");
  private static final Pattern TEST_PATH_REGEX =
      Pattern.compile("^/snippets/([^/]+)/tests/([^/]+)/run$");

  private final RunHandler handler;
  private final TestRunHandler testHandler;

  RunWebSocketConfig(RunHandler handler, TestRunHandler testHandler) {
    this.handler = handler;
    this.testHandler = testHandler;
  }

  @Override
  public void registerWebSocketHandlers(WebSocketHandlerRegistry registry) {
    // The test-run path is also a REST POST: the WebSocket mapping must be asked first, and
    // (see upgradeOnlyMatching) answer only to real upgrade requests.
    if (registry instanceof ServletWebSocketHandlerRegistry servletRegistry) {
      servletRegistry.setOrder(-1);
    }
    // Authentication is the token (not cookies), so any origin may open the socket.
    registry
        .addHandler(handler, PATH)
        .addInterceptors(new IdentityInterceptor(PATH_REGEX))
        .setAllowedOrigins("*");
    registry
        .addHandler(testHandler, TEST_PATH)
        .addInterceptors(new IdentityInterceptor(TEST_PATH_REGEX))
        .setAllowedOrigins("*");
  }

  /**
   * Makes the WebSocket handler mapping match only WebSocket upgrade requests, so a plain HTTP
   * request to the same path (the REST {@code POST /snippets/{id}/tests/{testId}/run}) still
   * reaches its controller.
   */
  @Bean
  static BeanPostProcessor upgradeOnlyMatching() {
    return new BeanPostProcessor() {
      @Override
      public Object postProcessAfterInitialization(Object bean, String beanName) {
        if (bean instanceof WebSocketHandlerMapping mapping) {
          mapping.setWebSocketUpgradeMatch(true);
        }
        return bean;
      }
    };
  }

  /** Tomcat's default text buffer is 8 KB: program output may be larger. */
  @Bean
  WebServerFactoryCustomizer<TomcatServletWebServerFactory> webSocketBuffers() {
    return factory ->
        factory.addContextCustomizers(context ->
            context.addParameter(
                "org.apache.tomcat.websocket.textBufferSize",
                String.valueOf(RunHandler.MAX_MESSAGE_BYTES)));
  }

  /**
   * Copies the authenticated user, the snippet id and (test path) the test id into the session
   * attributes.
   */
  static final class IdentityInterceptor implements HandshakeInterceptor {

    private final Pattern pathRegex;

    IdentityInterceptor(Pattern pathRegex) {
      this.pathRegex = pathRegex;
    }

    @Override
    public boolean beforeHandshake(
        ServerHttpRequest request,
        ServerHttpResponse response,
        WebSocketHandler wsHandler,
        Map<String, Object> attributes) {
      Authentication auth = SecurityContextHolder.getContext().getAuthentication();
      if (auth != null
          && !(auth instanceof AnonymousAuthenticationToken)
          && auth.isAuthenticated()
          && auth.getName() != null
          && !auth.getName().isBlank()) {
        attributes.put(ATTR_USER, auth.getName());
      }
      String requestId = RequestId.current();
      if (requestId != null) {
        attributes.put(ATTR_REQUEST_ID, requestId);
      }
      Matcher matcher = pathRegex.matcher(request.getURI().getPath());
      if (matcher.matches()) {
        try {
          UUID snippetId = UUID.fromString(matcher.group(1));
          if (matcher.groupCount() > 1) {
            attributes.put(ATTR_TEST, UUID.fromString(matcher.group(2)));
          }
          attributes.put(ATTR_SNIPPET, snippetId);
        } catch (IllegalArgumentException e) {
          // The handler closes with 1008 when an id is missing.
        }
      }
      return true;
    }

    @Override
    public void afterHandshake(
        ServerHttpRequest request,
        ServerHttpResponse response,
        WebSocketHandler wsHandler,
        Exception exception) {
      // Nothing to do.
    }
  }
}
