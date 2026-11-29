package com.example.TwinSpace.web;

import com.example.TwinSpace.domain.Device;
import com.example.TwinSpace.sim.AnalyticsService;
import com.example.TwinSpace.sim.AssistantService;
import com.example.TwinSpace.sim.Dtos;
import com.example.TwinSpace.sim.StreamHub;
import com.example.TwinSpace.sim.TwinEngine;
import java.util.List;
import java.util.Map;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

@RestController
@RequestMapping("/api")
public class TwinController {

    private final TwinEngine engine;
    private final StreamHub hub;
    private final AnalyticsService analytics;
    private final AssistantService assistant;

    public TwinController(TwinEngine engine, StreamHub hub, AnalyticsService analytics, AssistantService assistant) {
        this.engine = engine;
        this.hub = hub;
        this.analytics = analytics;
        this.assistant = assistant;
    }

    /** Static structure: building, floors, rooms (with floor-plan geometry) and devices. */
    @GetMapping("/twin")
    public Dtos.TwinModel twin() {
        return engine.model();
    }

    @GetMapping("/snapshot")
    public Dtos.Snapshot snapshot() {
        return engine.snapshot();
    }

    /** Live feed: a "snapshot" Server-Sent Event every simulation tick. */
    @GetMapping(path = "/stream", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    public SseEmitter stream() {
        return hub.open(engine.snapshot());
    }

    @GetMapping("/history")
    public List<Dtos.BuildingPoint> buildingHistory() {
        return engine.buildingHistory();
    }

    @GetMapping("/rooms/{id}/history")
    public List<Dtos.RoomPoint> roomHistory(@PathVariable long id) {
        return engine.roomHistory(id);
    }

    @PutMapping("/rooms/{id}/setpoint")
    public Map<String, Object> setpoint(@PathVariable long id, @RequestBody Dtos.ValueRequest req) {
        engine.setSetpoint(id, req.value() == null ? 24 : req.value());
        return Map.of("ok", true);
    }

    /** Scenario: force a head-count in a room (value = null returns it to the timetable). */
    @PutMapping("/rooms/{id}/occupancy")
    public Map<String, Object> occupancy(@PathVariable long id, @RequestBody Dtos.ValueRequest req) {
        engine.setOccupancyOverride(id, req.value());
        return Map.of("ok", true);
    }

    @PostMapping("/rooms/{id}/all-off")
    public Map<String, Object> allOff(@PathVariable long id) {
        return Map.of("switchedOff", engine.roomAllOff(id));
    }

    @PostMapping("/devices/{id}/power")
    public Map<String, Object> power(@PathVariable long id, @RequestBody Dtos.PowerRequest req) {
        return deviceResult(engine.setPower(id, req.on()));
    }

    @PostMapping("/devices/{id}/repair")
    public Map<String, Object> repair(@PathVariable long id) {
        return deviceResult(engine.repair(id));
    }

    @PostMapping("/devices/{id}/fault")
    public Map<String, Object> fault(@PathVariable long id) {
        return deviceResult(engine.injectFault(id));
    }

    /** Prediction: next hour for one room. */
    @GetMapping("/rooms/{id}/forecast")
    public Dtos.RoomForecast roomForecast(@PathVariable long id) {
        return engine.forecast(id);
    }

    /** Prediction: building power for the next 6 hours and projected energy for the day. */
    @GetMapping("/forecast")
    public Dtos.BuildingForecast buildingForecast() {
        return analytics.buildingForecast();
    }

    /** Historical analytics from stored readings, for the whole building or one room. */
    @GetMapping("/analytics")
    public Dtos.Analytics analytics(@RequestParam(required = false) Long roomId,
                                    @RequestParam(defaultValue = "7") int days) {
        return analytics.analytics(roomId, days);
    }

    @PostMapping("/assistant")
    public Dtos.AskResponse ask(@RequestBody Dtos.AskRequest req) {
        return assistant.ask(req.question(), req.roomId());
    }

    @GetMapping("/alerts")
    public List<Dtos.AlertDto> alerts() {
        return engine.allAlerts();
    }

    @PostMapping("/alerts/{id}/ack")
    public Map<String, Object> ack(@PathVariable long id) {
        engine.acknowledge(id);
        return Map.of("ok", true);
    }

    @PutMapping("/sim")
    public Dtos.Settings settings(@RequestBody Dtos.SettingsRequest req) {
        engine.updateSettings(req);
        return engine.snapshot().settings();
    }

    /** Fast-forwards the simulated clock (1..240 minutes) so scenario effects can be shown quickly in a demo. */
    @PostMapping("/sim/advance")
    public Dtos.Snapshot advance(@RequestParam(defaultValue = "30") int minutes) {
        return engine.advance(minutes);
    }

    private static Map<String, Object> deviceResult(Device d) {
        return Map.of("id", d.id, "status", d.status.name());
    }
}
