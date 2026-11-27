package com.lcode.makerchecker.controller;

import com.lcode.makerchecker.service.WorkspaceService;
import jakarta.servlet.http.HttpServletRequest;
import java.util.List;
import java.util.Map;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/workspace")
public class WorkspaceController {
    private final WorkspaceService service;
    public WorkspaceController(WorkspaceService service) { this.service=service; }
    @GetMapping public Map<String,Object> capabilities(HttpServletRequest request) {
        return service.capabilities(id(request),token(request));
    }
    @GetMapping("/requests") public List<Map<String,Object>> requests(HttpServletRequest request,
            @RequestParam(defaultValue="") String status,@RequestParam(defaultValue="0") int page) {
        return service.requests(id(request),token(request),status,page);
    }
    @GetMapping("/requests/{auth}") public Map<String,Object> detail(HttpServletRequest request,@PathVariable long auth) {
        return service.detail(id(request),token(request),auth);
    }
    private long id(HttpServletRequest r) { return (Long)r.getAttribute("MC_SESSION_ID"); }
    private String token(HttpServletRequest r) { return (String)r.getAttribute("MC_SESSION_TOKEN"); }
}
