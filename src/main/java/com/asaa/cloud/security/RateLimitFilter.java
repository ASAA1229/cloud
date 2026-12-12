package com.asaa.cloud.security;

import java.io.IOException;
import java.nio.charset.StandardCharsets;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.web.filter.OncePerRequestFilter;

/**
 * Applies {@link RateLimiter} to the API ({@code /api/**}). Runs after bearer-token authentication, so a signed-in
 * caller is limited per identity and cannot dodge the limit by changing address; anyone else is limited per address.
 * Requests over the limit get 429 with a Retry-After header and an RFC 9457 problem body.
 *
 * <p>The address is the TCP peer address. If the app is put behind a reverse proxy, configure Spring's
 * forwarded-header handling for that proxy only; client-supplied X-Forwarded-For is never trusted here.</p>
 *
 * <p>Not a Spring bean on purpose: as a bean it would also be registered as a plain servlet filter and run twice.</p>
 */
class RateLimitFilter extends OncePerRequestFilter {

    private final RateLimiter limiter;

    RateLimitFilter(RateLimiter limiter) {
        this.limiter = limiter;
    }

    @Override
    protected boolean shouldNotFilter(HttpServletRequest request) {
        return !request.getRequestURI().startsWith("/api/");
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        Authentication auth = SecurityContextHolder.getContext().getAuthentication();
        RateLimiter.Decision decision = auth instanceof JwtAuthenticationToken jwt && jwt.isAuthenticated()
            ? limiter.check(jwt.getToken().getIssuer() + "|" + jwt.getToken().getSubject(), true)
            : limiter.check(request.getRemoteAddr(), false);
        response.setHeader("RateLimit-Limit", Long.toString(decision.limit()));
        response.setHeader("RateLimit-Remaining", Long.toString(decision.remaining()));
        if (decision.allowed()) {
            chain.doFilter(request, response);
            return;
        }
        response.setStatus(HttpStatus.TOO_MANY_REQUESTS.value());
        response.setHeader("Retry-After", Long.toString(decision.retryAfterSeconds()));
        response.setContentType(MediaType.APPLICATION_PROBLEM_JSON_VALUE);
        response.setCharacterEncoding(StandardCharsets.UTF_8.name());
        // Same shape as the API's other problem details; the path is reduced to safe characters, so no JSON escaping is needed.
        response.getWriter().write("{\"type\":\"about:blank\",\"title\":\"Too many requests\",\"status\":429,"
            + "\"detail\":\"Rate limit exceeded. Retry after " + decision.retryAfterSeconds() + " seconds.\","
            + "\"instance\":\"" + request.getRequestURI().replaceAll("[^A-Za-z0-9/._-]", "") + "\"}");
    }
}
