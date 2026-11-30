package com.ingsis.snippets.common.error;

/**
 * Language stopped the user's code after its execution timeout. A normal outcome of user code (an
 * infinite loop), so it is a 422 with Language's message, not a downstream failure.
 */
public class ExecutionTimeoutException extends ApiException {

  public ExecutionTimeoutException(String message) {
    super(ErrorCode.EXECUTION_TIMEOUT, message);
  }
}
