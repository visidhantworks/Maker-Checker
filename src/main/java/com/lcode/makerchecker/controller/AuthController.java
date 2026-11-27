
package com.lcode.makerchecker.controller;

import com.lcode.makerchecker.dto.request.LoginRequest;
import com.lcode.makerchecker.dto.response.LoginResponse;
import com.lcode.makerchecker.service.AuthService;
import jakarta.validation.Valid;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseCookie;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.util.Map;

@RestController
@RequestMapping("/api/auth")
public class AuthController {

    private final AuthService authService;

    private final com.lcode.makerchecker.security.SessionCookiePolicy cookies;

    public AuthController(AuthService authService, com.lcode.makerchecker.security.SessionCookiePolicy cookies) {
        this.authService = authService;
        this.cookies = cookies;
    }

    @PostMapping("/login")
    public ResponseEntity<LoginResponse> login(
            @Valid @RequestBody LoginRequest request) {

        try {
            Map<String, Object> result = authService.login(
                    request.getUsername(),
                    request.getPassword(),
                    request.getChannel()
            );

            String sessionToken = (String) result.get("sessionToken");

            ResponseCookie cookie = ResponseCookie
                    .from("MC_SESSION", sessionToken)
                    .httpOnly(true)
                    .secure(cookies.secure())
                    .sameSite("Strict")
                    .path("/")
                    .build();

            LoginResponse response = new LoginResponse(
                    "Login successful",
                    (String) result.get("userId"),
                    (String) result.get("channel"),
                    ((Number) result.get("entityId")).longValue(),
                    ((Number) result.get("sessionId")).longValue()
            );

            return ResponseEntity.ok()
                    .header(HttpHeaders.SET_COOKIE, cookie.toString())
                    .body(response);

        } catch (IllegalArgumentException ex) {
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED)
                    .body(new LoginResponse(
                            "Invalid login or entity assignment",
                            null,
                            null
                    ));
        }
    }
}
