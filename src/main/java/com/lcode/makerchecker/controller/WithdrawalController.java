package com.lcode.makerchecker.controller;

import com.lcode.makerchecker.service.WithdrawalService;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.Map;

@RestController
@RequestMapping("/api/authorizations")
public class WithdrawalController {

    private final WithdrawalService withdrawalService;

    public WithdrawalController(WithdrawalService withdrawalService) {
        this.withdrawalService = withdrawalService;
    }

    @PostMapping("/{authId}/withdraw")
    public ResponseEntity<?> withdraw(
            @PathVariable long authId,
            @RequestParam String idempotencyKey,
            HttpServletRequest request) {
        Object sessionIdValue = request.getAttribute("MC_SESSION_ID");
        Object sessionTokenValue = request.getAttribute("MC_SESSION_TOKEN");
        if (!(sessionIdValue instanceof Long sessionId)
                || !(sessionTokenValue instanceof String sessionToken)
                || sessionToken.isBlank()) {
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED).body(Map.of(
                    "successful", false, "code", "SESSION_REQUIRED",
                    "message", "Authenticated session is required"));
        }
        withdrawalService.withdraw(sessionId, sessionToken, authId, idempotencyKey);
        return ResponseEntity.ok(Map.of("successful", true, "authId", authId,
                "status", "X", "message", "Request withdrawn"));
    }
}
