package com.lcode.makerchecker.controller;

import com.lcode.makerchecker.service.PinProofTransactionService;
import com.lcode.makerchecker.service.PinProtocolException;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;
import java.util.Map;

@RestController
@RequestMapping ("/api")
public class PinProofController {
    private final PinProofTransactionService service;
    public PinProofController(PinProofTransactionService service) { this.service = service; }

    @PostMapping("/auth/pin-enrollment")
    public ResponseEntity<Map<String, Object>> enroll(@RequestBody Map<String, String> body, HttpServletRequest request) {
        Map<String, Object> result = service.enroll(sessionId(request), token(request), body.get("pin"));
        int status = Boolean.TRUE.equals(result.get("successful")) ? 200
                : "LOCKED_OUT".equals(result.get("code")) ? 423
                : "PIN_RATE_LIMITED".equals(result.get("code")) ? 429 : 400;
        return ResponseEntity.status(status).header("Cache-Control", "no-store").body(result);
    }

    @PostMapping("/confirmations/{confirmId}/pin-challenge")
    public ResponseEntity<Map<String, Object>> challenge(@PathVariable long confirmId,
            @RequestBody Map<String, String> body, HttpServletRequest request) {
        return ResponseEntity.ok().header("Cache-Control", "no-store").body(
                service.challenge(confirmId, sessionId(request), token(request), body.get("clientNonce")));
    }

    private long sessionId(HttpServletRequest request) {
        Object value = request.getAttribute("MC_SESSION_ID");
        if (value instanceof Long id && id > 0) return id;
        throw new PinProtocolException("SESSION_REQUIRED", 401, "Authenticated session required");
    }

    private String token(HttpServletRequest request) {
        Object value = request.getAttribute("MC_SESSION_TOKEN");
        if (value instanceof String token && !token.isBlank()) return token;
        throw new PinProtocolException("SESSION_REQUIRED", 401, "Authenticated session required");
    }
}
