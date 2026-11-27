package com.lcode.makerchecker.controller;

import com.lcode.makerchecker.service.BackofficeAuditService;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/backoffice/audit/requests")
public class BackofficeAuditController {
    private final BackofficeAuditService audit;

    public BackofficeAuditController(BackofficeAuditService audit) {
        this.audit = audit;
    }

    @GetMapping
    public BackofficeAuditService.RequestPage requests(HttpServletRequest request,
            @RequestParam(required = false) Long authId, @RequestParam(defaultValue = "0") int page) {
        return audit.requests(sessionId(request), token(request), authId, page);
    }

    @GetMapping("/{authId}")
    public BackofficeAuditService.TimelinePage timeline(HttpServletRequest request,
            @PathVariable long authId, @RequestParam(defaultValue = "0") int page) {
        return audit.timeline(sessionId(request), token(request), authId, page);
    }

    private static long sessionId(HttpServletRequest request) {
        return (Long) request.getAttribute("MC_SESSION_ID");
    }

    private static String token(HttpServletRequest request) {
        return (String) request.getAttribute("MC_SESSION_TOKEN");
    }
}
