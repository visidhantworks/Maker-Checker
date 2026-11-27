package com.lcode.makerchecker.controller;

import com.lcode.makerchecker.service.CheckerQueueService;
import com.lcode.makerchecker.service.CheckerQueueService.InvalidQueueSessionException;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.Map;

@RestController
@RequestMapping("/api/checker")
public class CheckerQueueController {

    private final CheckerQueueService checkerQueueService;

    public CheckerQueueController(CheckerQueueService checkerQueueService) {
        this.checkerQueueService = checkerQueueService;
    }

    @GetMapping("/queue")
    public ResponseEntity<?> getQueue(HttpServletRequest request) {
        if (!(request.getAttribute("MC_SESSION_ID") instanceof Long sessionId) || sessionId <= 0
                || !(request.getAttribute("MC_SESSION_TOKEN") instanceof String token) || token.isBlank()) {
            return ResponseEntity.status(401).body(Map.of(
                    "code", "SESSION_REQUIRED", "message", "Valid session required"));
        }
        try {
            return ResponseEntity.ok(checkerQueueService.getPendingQueue(sessionId, token));
        } catch (InvalidQueueSessionException exception) {
            return ResponseEntity.status(401).body(Map.of(
                    "code", "INVALID_SESSION", "message", "Session invalid or expired"));
        } catch (SecurityException exception) {
            return ResponseEntity.status(403).body(Map.of(
                    "code", "CHECKER_ROLE_REQUIRED", "message", "Checker access is required"));
        }
    }
}
