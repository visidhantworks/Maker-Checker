package com.lcode.makerchecker.controller;

import com.lcode.makerchecker.service.PostingConsoleService;
import com.lcode.makerchecker.service.PostingService;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import java.util.Map;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/backoffice/postings")
public class PostingController {
    private final PostingConsoleService console;
    private final PostingService posting;
    public PostingController(PostingConsoleService console,PostingService posting) { this.console=console; this.posting=posting; }
    public record Retry(@Positive long expectedAttemptId,@NotBlank @Pattern(regexp="[A-Za-z0-9_-]{16,100}") String idempotencyKey) { }
    public record Reconcile(@Positive long expectedAttemptId) { }
    @GetMapping public Map<String,Object> list(HttpServletRequest r,@RequestParam(defaultValue="ALL") String state,@RequestParam(defaultValue="0") int page) {
        return console.list(id(r),token(r),state,page);
    }
    @GetMapping("/{auth}") public Map<String,Object> detail(HttpServletRequest r,@PathVariable long auth) { return console.detail(id(r),token(r),auth); }
    @PostMapping("/{auth}/retry") public PostingService.PostingResult retry(HttpServletRequest r,@PathVariable long auth,@Valid @RequestBody Retry body) {
        return posting.retryApproved(auth,body.idempotencyKey(),body.expectedAttemptId(),id(r),token(r));
    }
    @PostMapping("/{auth}/reconcile") public PostingService.PostingResult reconcile(HttpServletRequest r,@PathVariable long auth,@Valid @RequestBody Reconcile body) {
        return posting.reconcileForUser(auth,body.expectedAttemptId(),id(r),token(r));
    }
    private long id(HttpServletRequest r) { return (Long)r.getAttribute("MC_SESSION_ID"); }
    private String token(HttpServletRequest r) { return (String)r.getAttribute("MC_SESSION_TOKEN"); }
}
