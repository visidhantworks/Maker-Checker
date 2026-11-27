package com.lcode.makerchecker.controller;

import com.lcode.makerchecker.service.BackofficeRuleService;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import java.math.BigDecimal;
import java.util.List;
import java.util.Map;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/backoffice")
public class BackofficeRuleController {
    private final BackofficeRuleService service;
    public BackofficeRuleController(BackofficeRuleService service) { this.service=service; }
    public record Stage(@NotBlank @Pattern(regexp="C|MC") String role,
                        @NotNull @Min(1) @Max(999) Integer count) { }
    public record Slab(@Positive long accountId,
                       @NotNull @DecimalMin("0") @Digits(integer=16,fraction=2) BigDecimal minAmount,
                       @DecimalMin("0") @Digits(integer=16,fraction=2) BigDecimal maxAmount) { }
    public record Definition(@Positive Long baseRuleId, @Positive long serviceId,
                             @NotBlank @Size(max=100) String name,
                             @NotBlank @Pattern(regexp="O|S|M|A|C") String type,
                             @NotNull @Min(1) @Max(999) Integer minApprovers,
                             @NotBlank @Pattern(regexp="Y|N") String orderedFlag,
                             @NotNull @Size(min=1,max=20) List<@NotNull @Valid Stage> stages,
                             @NotNull @Size(min=1,max=50) List<@NotNull @Valid Slab> slabs,
                             @Pattern(regexp="Y|N") String autoAuthAllowed) {
        public Definition(Long baseRuleId, long serviceId, String name, String type, Integer minApprovers,
                String orderedFlag, List<Stage> stages, List<Slab> slabs) {
            this(baseRuleId, serviceId, name, type, minApprovers, orderedFlag, stages, slabs, null);
        }
    }
    public record Decision(@NotNull Boolean approve) { }
    @GetMapping("/rules") public Map<String,Object> catalog(HttpServletRequest request) {
        return service.catalog(id(request),token(request));
    }
    @GetMapping("/rules/{rule}") public Map<String,Object> rule(HttpServletRequest request,@PathVariable long rule) {
        return service.rule(id(request),token(request),rule);
    }
    @GetMapping("/rule-drafts") public List<Map<String,Object>> drafts(HttpServletRequest request) {
        return service.drafts(id(request),token(request));
    }
    @GetMapping("/rule-drafts/{draft}") public Map<String,Object> draft(HttpServletRequest request,@PathVariable long draft) {
        return service.draft(id(request),token(request),draft);
    }
    @PostMapping("/rule-drafts") public Map<String,Object> propose(HttpServletRequest request,@Valid @RequestBody Definition body) {
        return Map.of("successful",true,"draftId",service.propose(id(request),token(request),body));
    }
    @PostMapping("/rule-drafts/{draft}/decision") public Map<String,Object> decide(HttpServletRequest request,
            @PathVariable long draft,@Valid @RequestBody Decision body) {
        service.decide(id(request),token(request),draft,body.approve()); return Map.of("successful",true);
    }
    private long id(HttpServletRequest r) { return (Long)r.getAttribute("MC_SESSION_ID"); }
    private String token(HttpServletRequest r) { return (String)r.getAttribute("MC_SESSION_TOKEN"); }
}
