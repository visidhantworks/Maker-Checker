
package com.lcode.makerchecker.controller;

import com.lcode.makerchecker.repository.SessionRepository;
import jakarta.servlet.http.Cookie;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.http.HttpHeaders;
import org.springframework.http.ResponseCookie;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.util.Map;

@RestController
@RequestMapping("/api/auth")
public class AuthLogoutController {

    private final SessionRepository sessionRepository;
    private final com.lcode.makerchecker.security.SessionCookiePolicy cookies;

    public AuthLogoutController(SessionRepository sessionRepository, com.lcode.makerchecker.security.SessionCookiePolicy cookies) {
        this.sessionRepository = sessionRepository;
        this.cookies = cookies;
    }

    @PostMapping("/logout")
    public ResponseEntity<Map<String, String>> logout(
            @RequestHeader("X-Session-Id") long sessionId,
            HttpServletRequest request) {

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

        if (token == null || token.isBlank()) {
            return ResponseEntity.status(401)
                    .body(Map.of("code", "SESSION_REQUIRED",
                            "message", "Valid session required"));
        }

            sessionRepository.endSession(sessionId, token);

            ResponseCookie clearedCookie = ResponseCookie
                    .from("MC_SESSION", "")
                    .httpOnly(true)
                    .secure(this.cookies.secure())
                    .sameSite("Strict")
                    .path("/")
                    .maxAge(0)
                    .build();

            return ResponseEntity.ok()
                    .header(HttpHeaders.SET_COOKIE, clearedCookie.toString())
                    .body(Map.of("message", "Logout successful"));

    }
}
