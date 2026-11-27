
package com.lcode.makerchecker.controller;

import com.lcode.makerchecker.service.CheckerQueueService;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.Map;

@RestController
@RequestMapping("/api/auth")
public class AuthMeController {

    private final CheckerQueueService checkerQueueService;

    public AuthMeController(CheckerQueueService checkerQueueService) {
        this.checkerQueueService = checkerQueueService;
    }

    @GetMapping("/me")
    public Map<String, Object> me(HttpServletRequest request) {
        return Map.of(
                "message", "Session accepted",
                "status", "authenticated",
                "canCheck", checkerQueueService.hasCheckerRole(
                        (Long) request.getAttribute("MC_SESSION_ID"),
                        (String) request.getAttribute("MC_SESSION_TOKEN"))
        );
    }

    @GetMapping("/session-status")
    public ResponseEntity<Void> sessionStatus() {
        // The session filter has validated the session. This read does not refresh activity.
        return ResponseEntity.noContent().cacheControl(CacheControl.noStore()).build();
    }
}
