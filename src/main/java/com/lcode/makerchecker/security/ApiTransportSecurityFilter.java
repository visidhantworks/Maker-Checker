package com.lcode.makerchecker.security;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.core.env.Environment;
import org.springframework.core.env.Profiles;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;
import java.io.IOException;
import java.util.Set;

@Component
@Order(Ordered.HIGHEST_PRECEDENCE)
public class ApiTransportSecurityFilter extends OncePerRequestFilter {
    private static final Set<String> LOOPBACK = Set.of("127.0.0.1", "::1", "0:0:0:0:0:0:0:1");
    private final boolean allowLocalHttp;

    public ApiTransportSecurityFilter(Environment environment,
            @Value("${makerchecker.security.allow-local-http:false}") boolean allowLocalHttp) {
        this.allowLocalHttp = allowLocalHttp && environment.acceptsProfiles(Profiles.of("dev & !prod & !production"));
    }

    @Override
    protected boolean shouldNotFilter(HttpServletRequest request) {
        return !request.getRequestURI().startsWith("/api/");
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response,
                                   FilterChain chain) throws ServletException, IOException {
        response.setHeader("Cache-Control", "no-store");
        if (!request.isSecure() && !(allowLocalHttp && LOOPBACK.contains(request.getRemoteAddr()))) {
            response.setStatus(426);
            response.setContentType("application/json");
            var body = ApiErrors.body(new ApiErrors.Error(426, "HTTPS_REQUIRED", "Use HTTPS for API requests"));
            response.getWriter().write("{\"successful\":false,\"code\":\"HTTPS_REQUIRED\",\"message\":\"Use HTTPS for API requests\",\"correlationId\":\""
                    + body.get("correlationId") + "\"}");
            return;
        }
        chain.doFilter(request, response);
    }
}
