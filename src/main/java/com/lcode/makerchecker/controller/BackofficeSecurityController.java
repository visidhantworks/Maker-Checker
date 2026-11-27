package com.lcode.makerchecker.controller;

import com.lcode.makerchecker.service.BackofficeSecurityService;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import java.util.List;
import java.util.Map;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/backoffice")
public class BackofficeSecurityController {
    private final BackofficeSecurityService service;
    public BackofficeSecurityController(BackofficeSecurityService service) { this.service=service; }
    public record RuleChange(@Positive long ruleId,@Min(1) @Max(999) int stageOrder,@Min(1) @Max(999) int requiredCount) { }
    public record Decision(@NotNull Boolean approve) { }
    @GetMapping("/rule-changes")
    public List<Map<String,Object>> list(HttpServletRequest request) { return service.changes(id(request),token(request)); }
    @PostMapping("/rule-changes")
    public Map<String,Object> propose(@Valid @RequestBody RuleChange body,HttpServletRequest request) {
        return Map.of("successful",true,"changeId",service.propose(id(request),token(request),body.ruleId(),body.stageOrder(),body.requiredCount()));
    }
    @PostMapping("/rule-changes/{changeId}/decision")
    public Map<String,Object> decide(@PathVariable long changeId,@Valid @RequestBody Decision body,HttpServletRequest request) {
        service.decide(id(request),token(request),changeId,body.approve()); return Map.of("successful",true);
    }
    @PostMapping("/users/{userId}/unlock")
    public Map<String,Object> unlock(@PathVariable String userId,HttpServletRequest request) {
        service.unlock(id(request),token(request),userId); return Map.of("successful",true);
    }
    private long id(HttpServletRequest request) { return (Long) request.getAttribute("MC_SESSION_ID"); }
    private String token(HttpServletRequest request) { return (String) request.getAttribute("MC_SESSION_TOKEN"); }
}
