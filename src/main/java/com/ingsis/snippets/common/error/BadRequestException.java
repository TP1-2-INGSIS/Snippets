package com.ingsis.snippets.common.error;

import java.util.List;
import java.util.Map;

public class BadRequestException extends ApiException {

  public BadRequestException(String message) {
    super(ErrorCode.BAD_REQUEST, message);
  }

  private BadRequestException(String message, List<?> details) {
    super(ErrorCode.BAD_REQUEST, message, details, null);
  }

  /** Same shape as a bean validation failure: {@code details: [{field, message}]}. */
  public static BadRequestException invalidField(String field, String message) {
    return new BadRequestException(
        "Invalid request", List.of(Map.of("field", field, "message", message)));
  }
}
