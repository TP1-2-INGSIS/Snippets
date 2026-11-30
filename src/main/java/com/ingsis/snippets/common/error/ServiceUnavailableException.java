package com.ingsis.snippets.common.error;

/** A downstream service is failing and its circuit breaker is open: 503, fail fast. */
public class ServiceUnavailableException extends ApiException {

  public ServiceUnavailableException(String message) {
    super(ErrorCode.SERVICE_UNAVAILABLE, message);
  }
}
