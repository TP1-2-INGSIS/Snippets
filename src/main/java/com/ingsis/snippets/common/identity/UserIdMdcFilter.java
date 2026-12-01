package com.ingsis.snippets.common.identity;

import com.ingsis.snippets.common.logging.LogContext;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import org.slf4j.MDC;
import org.springframework.security.authentication.AnonymousAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.filter.OncePerRequestFilter;

/**
 * Exposes the authenticated user ({@code sub}) in the logging MDC as {@code userId} for the rest of
 * the request, and always clears it afterwards. Runs right after authentication.
 */
final class UserIdMdcFilter extends OncePerRequestFilter {

  @Override
  protected void doFilterInternal(
      HttpServletRequest request, HttpServletResponse response, FilterChain chain)
      throws ServletException, IOException {
    Authentication auth = SecurityContextHolder.getContext().getAuthentication();
    if (auth != null
        && !(auth instanceof AnonymousAuthenticationToken)
        && auth.isAuthenticated()
        && auth.getName() != null
        && !auth.getName().isBlank()) {
      MDC.put(LogContext.USER_ID, auth.getName());
    }
    try {
      chain.doFilter(request, response);
    } finally {
      MDC.remove(LogContext.USER_ID);
    }
  }
}
