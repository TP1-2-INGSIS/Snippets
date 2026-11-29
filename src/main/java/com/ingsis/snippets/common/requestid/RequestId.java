package com.ingsis.snippets.common.requestid;

import java.util.UUID;
import java.util.regex.Pattern;
import org.slf4j.MDC;

/** Request correlation id: header name, MDC key and validation shared by the inbound filter. */
public final class RequestId {

  public static final String HEADER = "X-Request-ID";

  public static final String MDC_KEY = "requestId";

  /** Defensive: the id goes into logs and response headers, so only a safe subset is accepted. */
  private static final Pattern VALID = Pattern.compile("^[A-Za-z0-9._-]{1,128}$");

  private RequestId() {}

  /** The incoming id when it is well-formed, otherwise a fresh UUID. */
  public static String resolve(String incoming) {
    return incoming != null && VALID.matcher(incoming).matches()
        ? incoming
        : UUID.randomUUID().toString();
  }

  /** The id of the request being served by the current thread, or {@code null}. */
  public static String current() {
    return MDC.get(MDC_KEY);
  }
}
