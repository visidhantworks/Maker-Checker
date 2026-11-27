
package com.lcode.makerchecker.security;

import com.lcode.makerchecker.service.SessionContextService;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.Cookie;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.stereotype.Component;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.util.regex.Pattern;

@Component
public class SessionAuthFilter extends OncePerRequestFilter {

    // SessionTokenService encodes 32 random bytes as unpadded Base64 URL.
    private static final Pattern QUEUE_SESSION_TOKEN = Pattern.compile("[A-Za-z0-9_-]{43}");

    private final SessionContextService sessionContextService;
    private final SessionRegistry registry;

    @Value("${management.server.port:-1}")
    private int managementPort;

    public SessionAuthFilter(SessionContextService sessionContextService, SessionRegistry registry) {
        this.sessionContextService = sessionContextService;
        this.registry = registry;
    }
    @Override
    protected boolean shouldNotFilter(HttpServletRequest request) {
        String path = request.getRequestURI();

        return (managementPort > 0 && request.getLocalPort() == managementPort
                    && path.equals("/actuator/prometheus"))
                || path.equals("/")
                || path.equals("/index.html")
                || path.equals("/app.css")
                || path.equals("/app.js")
                || path.equals("/pin-proof.mjs")
                || path.equals("/rule-editor.mjs")
                || path.equals("/posting-console.mjs")
                || path.equals("/audit-timeline.mjs")
                || path.equals("/api/auth/login")
                || path.startsWith("/actuator/health");
 
    }

    @Override
    protected void doFilterInternal(
            HttpServletRequest request,
            HttpServletResponse response,
            FilterChain filterChain
    ) throws ServletException, IOException {

        String token = null;
        Cookie[] cookies = request.getCookies();

        if (cookies != null) {
            for (Cookie cookie : cookies) {
                if ("MC_SESSION".equals(cookie.getName())) {
                    token = cookie.getValue();
                    break;
                }
            }
        }

        String sessionIdHeader = request.getHeader("X-Session-Id");

        if (token == null || token.isBlank()
                || sessionIdHeader == null || sessionIdHeader.isBlank()) {
            writeUnauthorized(response, "SESSION_REQUIRED",
                    "Valid session required");
            return;
        }

        final long sessionId;

        try {
            sessionId = Long.parseLong(sessionIdHeader);
            if (sessionId <= 0) {
                writeUnauthorized(response, "INVALID_SESSION",
                        "Session invalid or expired");
                return;
            }
        } catch (NumberFormatException ex) {
            writeUnauthorized(response, "INVALID_SESSION",
                    "Session invalid or expired");
            return;
        }

        if (!QUEUE_SESSION_TOKEN.matcher(token).matches()) {
            writeUnauthorized(response, "INVALID_SESSION", "Session invalid or expired");
            return;
        }
        switch (registry.validate(sessionId, token)) {
            case INVALID -> {
                writeUnauthorized(response, "INVALID_SESSION", "Session invalid or expired");
                return;
            }
            case REPLACED -> {
                writeError(response, ApiErrors.classify(new SessionReplacedException()));
                return;
            }
            case ACTIVE -> { }
        }

        if ("GET".equals(request.getMethod()) && "/api/checker/queue".equals(request.getRequestURI())) {
            // The queue validates and clears Oracle context on its transaction's own connection.
            request.setAttribute("MC_SESSION_ID", sessionId);
            request.setAttribute("MC_SESSION_TOKEN", token);
            filterChain.doFilter(request, response);
            if (response.getStatus() == 401) registry.invalidate(sessionId);
            return;
        }

        try {
            sessionContextService.validateSession(sessionId, token);
        } catch (RuntimeException ex) {
            var error = ApiErrors.classify(ex);
            if (error.status() == 401) registry.invalidate(sessionId);
            writeError(response, error);
            return;
        }
        request.setAttribute("MC_SESSION_ID", sessionId);
        request.setAttribute("MC_SESSION_TOKEN", token);

        filterChain.doFilter(request, response);
    }

    private void writeUnauthorized(
            HttpServletResponse response,
            String code,
            String message
    ) throws IOException {
        writeError(response, new ApiErrors.Error(401, code, message));
    }

    private void writeError(HttpServletResponse response, ApiErrors.Error error) throws IOException {
        var body = ApiErrors.body(error);
        response.setStatus(error.status());
        response.setContentType("application/json");
        response.setCharacterEncoding("UTF-8");
        response.getWriter().write(
                "{\"code\":\"" + error.code() + "\",\"message\":\"" + error.message()
                        + "\",\"correlationId\":\"" + body.get("correlationId") + "\"}"
        );
    }
}
