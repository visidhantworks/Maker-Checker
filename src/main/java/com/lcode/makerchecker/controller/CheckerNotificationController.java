package com.lcode.makerchecker.controller;

import com.lcode.makerchecker.service.CheckerNotificationService;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.Map;

@RestController
@RequestMapping("/api/checker/notifications")
public class CheckerNotificationController {

    private final CheckerNotificationService notificationService;

    public CheckerNotificationController(
            CheckerNotificationService notificationService) {
        this.notificationService = notificationService;
    }

    @GetMapping
    public List<Map<String, Object>> getNotifications(
            HttpServletRequest request) {
        return notificationService.getNotifications(
                sessionId(request), sessionToken(request));
    }

    @GetMapping("/unread-count")
    public Map<String, Long> getUnreadCount(HttpServletRequest request) {
        long count = notificationService.getUnreadCount(
                sessionId(request), sessionToken(request));

        return Map.of("unreadCount", count);
    }

    @PatchMapping("/{notificationId}/read")
    public Map<String, String> markAsRead(
            @PathVariable long notificationId,
            HttpServletRequest request) {
        notificationService.markAsRead(
                sessionId(request), sessionToken(request), notificationId);

        return Map.of("status", "READ");
    }

    private long sessionId(HttpServletRequest request) {
        Object value = request.getAttribute("MC_SESSION_ID");

        if (!(value instanceof Long sessionId)) {
            throw new IllegalStateException("Authenticated session is missing");
        }

        return sessionId;
    }

    private String sessionToken(HttpServletRequest request) {
        Object value = request.getAttribute("MC_SESSION_TOKEN");

        if (!(value instanceof String token) || token.isBlank()) {
            throw new IllegalStateException("Authenticated session is missing");
        }

        return token;
    }
}
