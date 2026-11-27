package com.lcode.makerchecker.controller;

import com.lcode.makerchecker.dto.request.ConfirmApprovalRequest;
import com.lcode.makerchecker.service.PinConfirmationFacade;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import java.util.Map;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/confirmations/returns")
public class ReturnStageTwoController {
    private final PinConfirmationFacade service;

    public ReturnStageTwoController(PinConfirmationFacade service) {
        this.service = service;
    }

    @PostMapping("/{confirmId}/stage-two")
    public ResponseEntity<Map<String, Object>> execute(
            @PathVariable long confirmId,
            @Valid @RequestBody ConfirmApprovalRequest body,
            HttpServletRequest request) {
        Object id = request.getAttribute("MC_SESSION_ID");
        Object token = request.getAttribute("MC_SESSION_TOKEN");
        if (!(id instanceof Long sessionId) || !(token instanceof String sessionToken)
                || sessionToken.isBlank()) {
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED).body(Map.of(
                    "successful", false, "code", "SESSION_REQUIRED", "message", "Authenticated session is required"));
        }
        if (confirmId <= 0) {
            return ResponseEntity.badRequest().body(Map.of(
                    "successful", false, "code", "INVALID_CONFIRMATION_ID", "message", "Invalid confirmation ID"));
        }
        Map<String, Object> result = service.returned(confirmId, sessionId, sessionToken, body.tpin());
        String code = String.valueOf(result.get("code"));
        HttpStatus status = Boolean.TRUE.equals(result.get("successful")) ? HttpStatus.OK
                : "LOCKED_OUT".equals(code) ? HttpStatus.LOCKED
                : "UNAVAILABLE".equals(code) ? HttpStatus.SERVICE_UNAVAILABLE
                : "UNKNOWN_USER".equals(code) ? HttpStatus.UNAUTHORIZED : HttpStatus.BAD_REQUEST;
        return ResponseEntity.status(status).body(result);
    }
}
