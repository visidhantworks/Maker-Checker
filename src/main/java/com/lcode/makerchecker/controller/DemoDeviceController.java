package com.lcode.makerchecker.controller;

import com.lcode.makerchecker.service.DemoDeviceService;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import java.util.List;
import java.util.Map;
import org.springframework.context.annotation.Profile;
import org.springframework.web.bind.annotation.*;

@RestController
@Profile("dev & !prod & !production")
@RequestMapping("/api/workspace/demo-devices")
public class DemoDeviceController {
    private final DemoDeviceService service;
    public DemoDeviceController(DemoDeviceService service) { this.service=service; }
    public record Registration(@NotNull Boolean active) { }
    @GetMapping public List<Map<String,Object>> list(HttpServletRequest r) { return service.list(id(r),token(r)); }
    @PutMapping("/{device}") public Map<String,Object> register(HttpServletRequest r,@PathVariable String device,
            @Valid @RequestBody Registration body) {
        service.register(id(r),token(r),device,body.active()); return Map.of("successful",true);
    }
    @GetMapping("/receipts") public List<Map<String,Object>> receipts(HttpServletRequest r) { return service.receipts(id(r),token(r)); }
    private long id(HttpServletRequest r) { return (Long)r.getAttribute("MC_SESSION_ID"); }
    private String token(HttpServletRequest r) { return (String)r.getAttribute("MC_SESSION_TOKEN"); }
}
