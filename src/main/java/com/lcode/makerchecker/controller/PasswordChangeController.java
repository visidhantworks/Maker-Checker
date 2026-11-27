package com.lcode.makerchecker.controller;

import com.lcode.makerchecker.service.PasswordChangeService;
import com.lcode.makerchecker.security.SessionCookiePolicy;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import java.util.Map;
import org.springframework.http.HttpHeaders;
import org.springframework.http.ResponseCookie;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

@RestController
public class PasswordChangeController {
    private final PasswordChangeService passwords;
    private final SessionCookiePolicy cookies;
    public PasswordChangeController(PasswordChangeService passwords, SessionCookiePolicy cookies) {
        this.passwords = passwords;
        this.cookies = cookies;
    }
    public record ChangePassword(@NotBlank @Size(max=128) String currentPassword,
                                 @NotBlank @Size(min=12, max=72) String newPassword) {
        @Override public String toString() { return "ChangePassword[redacted]"; }
    }
    @PostMapping("/api/auth/password")
    public ResponseEntity<Map<String, Object>> change(@Valid @RequestBody ChangePassword body, HttpServletRequest request) {
        passwords.change((Long) request.getAttribute("MC_SESSION_ID"), (String) request.getAttribute("MC_SESSION_TOKEN"),
                body.currentPassword(), body.newPassword());
        return ResponseEntity.ok().header(HttpHeaders.SET_COOKIE, ResponseCookie.from("MC_SESSION", "")
                .secure(cookies.secure()).httpOnly(true).sameSite("Strict").path("/").maxAge(0).build().toString())
                .body(Map.of("successful", true, "code", "PASSWORD_CHANGED", "message", "Password changed; sign in again"));
    }
}
