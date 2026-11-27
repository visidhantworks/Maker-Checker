
package com.lcode.makerchecker.controller;

import com.lcode.makerchecker.dto.request.ChatMessageRequest;
import com.lcode.makerchecker.dto.response.ChatMessageResponse;
import com.lcode.makerchecker.service.ChatService;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;

import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.util.List;
import java.util.Map;

@RestController
@RequestMapping("/api/authorizations/{authId}/chat")
public class ChatController {

    private final ChatService chatService;

    public ChatController(ChatService chatService) {
        this.chatService = chatService;
    }

    /**
     * Retrieve chat messages for an authorization request.
     */
    @GetMapping
    public ResponseEntity<?> getMessages(
            @PathVariable long authId,
            HttpServletRequest request) {

        if (authId <= 0) {
            return ResponseEntity.badRequest().body(Map.of(
                    "successful", false,
                    "code", "INVALID_AUTHORIZATION_ID",
                    "message", "Authorization ID must be positive"
            ));
        }

        SessionDetails session = sessionDetails(request);

        if (session == null) {
            return sessionRequired();
        }

        List<ChatMessageResponse> messages = chatService.getMessages(
                authId,
                session.sessionId(),
                session.sessionToken()
        );

        return ResponseEntity.ok(messages);
    }

    /**
     * Post a chat message for an authorization request.
     */
    @PostMapping
    public ResponseEntity<?> postMessage(
            @PathVariable long authId,
            @Valid @RequestBody ChatMessageRequest chatRequest,
            HttpServletRequest request) {

        if (authId <= 0) {
            return ResponseEntity.badRequest().body(Map.of(
                    "successful", false,
                    "code", "INVALID_AUTHORIZATION_ID",
                    "message", "Authorization ID must be positive"
            ));
        }

        SessionDetails session = sessionDetails(request);

        if (session == null) {
            return sessionRequired();
        }

        String clientIp = request.getRemoteAddr();
        String userAgent = request.getHeader("User-Agent");

        ChatMessageResponse response = chatService.postMessage(
                authId,
                session.sessionId(),
                session.sessionToken(),
                chatRequest.getMessageText(),
                clientIp,
                userAgent
        );

        return ResponseEntity.ok(response);
    }

    /**
     * Reads session details established by the authentication filter.
     */
    private SessionDetails sessionDetails(HttpServletRequest request) {
        Object sessionIdValue = request.getAttribute("MC_SESSION_ID");
        Object sessionTokenValue = request.getAttribute("MC_SESSION_TOKEN");

        if (sessionIdValue instanceof Long sessionId
                && sessionTokenValue instanceof String sessionToken
                && !sessionToken.isBlank()) {
            return new SessionDetails(sessionId, sessionToken);
        }

        return null;
    }

    private ResponseEntity<Map<String, Object>> sessionRequired() {
        return ResponseEntity.status(HttpStatus.UNAUTHORIZED).body(Map.of(
                "successful", false,
                "code", "SESSION_REQUIRED",
                "message", "Authenticated session is required"
        ));
    }

    private record SessionDetails(long sessionId, String sessionToken) {
    }
}
