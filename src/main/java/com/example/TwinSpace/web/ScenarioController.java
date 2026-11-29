package com.example.TwinSpace.web;

import com.example.TwinSpace.sim.Dtos;
import com.example.TwinSpace.sim.TwinEngine;
import java.util.List;
import java.util.Map;
import org.springframework.web.bind.annotation.*;

/**
 * What-if scenarios. Listing is open to every signed-in user; starting and stopping needs the OPERATOR or
 * ADMIN role (enforced in {@link com.example.TwinSpace.security.SecurityConfig}).
 */
@RestController
@RequestMapping("/api/scenarios")
public class ScenarioController {

    private final TwinEngine engine;

    public ScenarioController(TwinEngine engine) {
        this.engine = engine;
    }

    @GetMapping
    public List<Dtos.ScenarioDto> list() {
        return engine.scenarios();
    }

    /** The running scenario ({@code active} is null in normal operation) and the most recent runs. */
    @GetMapping("/status")
    public Map<String, Object> status() {
        Dtos.ScenarioStatus active = engine.snapshot().scenario();
        java.util.HashMap<String, Object> body = new java.util.HashMap<>();
        body.put("active", active);
        body.put("recent", engine.recentScenarioRuns());
        return body;
    }

    /** Starts a scenario; {@code durationMinutes} (simulated) is optional, 0 means "until stopped". */
    @PostMapping("/{id}/start")
    public Map<String, Object> start(@PathVariable String id, @RequestBody(required = false) Dtos.ScenarioRequest req) {
        Dtos.ScenarioStatus s = engine.startScenario(id, req == null ? null : req.durationMinutes());
        java.util.HashMap<String, Object> body = new java.util.HashMap<>();
        body.put("active", s);
        return body;
    }

    @PostMapping("/stop")
    public Map<String, Object> stop() {
        engine.stopScenario();
        return Map.of("ok", true);
    }
}
