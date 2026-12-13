package com.racpr.controller.config;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Objects;

/**
 * Enforces {@code X-Agent-Token} and {@code X-Admin-Token} authentication on API routes
 * when {@code racpr.security.enabled=true}.
 */
public class TokenAuthFilter extends OncePerRequestFilter {

    public static final String AGENT_TOKEN_HEADER = "X-Agent-Token";
    public static final String ADMIN_TOKEN_HEADER = "X-Admin-Token";

    private final SecurityProperties securityProperties;

    public TokenAuthFilter(SecurityProperties securityProperties) {
        this.securityProperties = Objects.requireNonNull(securityProperties, "securityProperties must not be null");
    }

    @Override
    protected void doFilterInternal(
            HttpServletRequest request,
            HttpServletResponse response,
            FilterChain filterChain) throws ServletException, IOException {
        if (!securityProperties.isEnabled()) {
            filterChain.doFilter(request, response);
            return;
        }

        String path = resolvePath(request);
        if (isAgentRoute(path)) {
            if (!tokensMatch(securityProperties.getAgentToken(), request.getHeader(AGENT_TOKEN_HEADER))) {
                rejectUnauthorized(response);
                return;
            }
            filterChain.doFilter(request, response);
            return;
        }

        if (isAdminRoute(path) || path.startsWith("/api/")) {
            if (!tokensMatch(securityProperties.getAdminToken(), request.getHeader(ADMIN_TOKEN_HEADER))) {
                rejectUnauthorized(response);
                return;
            }
            filterChain.doFilter(request, response);
            return;
        }

        // Static resources under "/" do not require authentication.
        filterChain.doFilter(request, response);
    }

    private String resolvePath(HttpServletRequest request) {
        String uri = request.getRequestURI();
        String contextPath = request.getContextPath();
        if (contextPath != null && !contextPath.isEmpty() && uri.startsWith(contextPath)) {
            return uri.substring(contextPath.length());
        }
        return uri;
    }

    private boolean isAgentRoute(String path) {
        return "/api/v1/telemetry".equals(path)
                || path.startsWith("/api/v1/agents/")
                || "/api/v1/agents".equals(path)
                || path.startsWith("/api/v1/actions/")
                || "/api/v1/actions".equals(path);
    }

    private boolean isAdminRoute(String path) {
        return "/api/v1/incidents".equals(path)
                || path.startsWith("/api/v1/incidents/")
                || "/api/v1/audit".equals(path)
                || path.startsWith("/api/v1/audit/");
    }

    private boolean tokensMatch(String expected, String provided) {
        if (expected == null || expected.isBlank() || provided == null || provided.isBlank()) {
            return false;
        }
        byte[] expectedBytes = expected.getBytes(StandardCharsets.UTF_8);
        byte[] providedBytes = provided.getBytes(StandardCharsets.UTF_8);
        return MessageDigest.isEqual(expectedBytes, providedBytes);
    }

    private void rejectUnauthorized(HttpServletResponse response) throws IOException {
        response.setStatus(HttpServletResponse.SC_UNAUTHORIZED);
        response.setContentType("application/json");
        response.getWriter().write("{\"error\":\"Unauthorized\"}");
    }
}
