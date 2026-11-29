package com.ingsis.snippets.common.requestid;

import java.io.IOException;
import org.springframework.http.HttpRequest;
import org.springframework.http.client.ClientHttpRequestExecution;
import org.springframework.http.client.ClientHttpRequestInterceptor;
import org.springframework.http.client.ClientHttpResponse;

/** Forwards the current request id ({@code X-Request-ID}) on outbound calls to other services. */
public class RequestIdInterceptor implements ClientHttpRequestInterceptor {

  @Override
  public ClientHttpResponse intercept(
      HttpRequest request, byte[] body, ClientHttpRequestExecution execution) throws IOException {
    String id = RequestId.current();
    if (id != null && !request.getHeaders().containsHeader(RequestId.HEADER)) {
      request.getHeaders().set(RequestId.HEADER, id);
    }
    return execution.execute(request, body);
  }
}
