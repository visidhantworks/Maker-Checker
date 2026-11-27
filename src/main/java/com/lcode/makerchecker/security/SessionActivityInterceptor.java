package com.lcode.makerchecker.security;

import com.lcode.makerchecker.service.SessionActivityService;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.context.annotation.Configuration;
import org.springframework.stereotype.Component;
import org.springframework.web.servlet.HandlerInterceptor;
import org.springframework.web.servlet.config.annotation.InterceptorRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

@Component
@Configuration
public class SessionActivityInterceptor implements HandlerInterceptor, WebMvcConfigurer {
    private final SessionActivityService activity;
    public SessionActivityInterceptor(SessionActivityService activity) { this.activity = activity; }

    @Override
    public void addInterceptors(InterceptorRegistry registry) { registry.addInterceptor(this).addPathPatterns("/api/**"); }

    @Override
    public boolean preHandle(HttpServletRequest request, HttpServletResponse response, Object handler) {
        // Passive reads, including queue and notification polling, must not refresh idle expiry.
        if (!"GET".equals(request.getMethod()) && !"HEAD".equals(request.getMethod())
                && !"OPTIONS".equals(request.getMethod())
                && request.getAttribute("MC_SESSION_ID") instanceof Long id
                && request.getAttribute("MC_SESSION_TOKEN") instanceof String token) {
            activity.recordUserAction(id, token);
        }
        return true;
    }
}
