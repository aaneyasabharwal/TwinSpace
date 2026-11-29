package com.example.TwinSpace.scenario;

import com.example.TwinSpace.domain.Device;
import com.example.TwinSpace.domain.DeviceStatus;
import com.example.TwinSpace.domain.Room;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Shared plumbing for scenarios: the descriptive fields, and bookkeeping that remembers what was changed so
 * {@link #revert} can restore it. Subclasses implement {@link #doApply}; most need no custom revert.
 */
public abstract class AbstractScenario implements Scenario {

    private final String id;
    private final String title;
    private final String description;
    private final List<String> effects;
    private final String category;
    private final int duration;
    private final int order;

    /** Rooms whose head-count this scenario forced. */
    private final List<Room> overridden = new ArrayList<>();
    /** Rooms whose ventilation this scenario changed. */
    private final List<Room> ventilated = new ArrayList<>();
    /** Devices this scenario switched, with the status to put back. */
    private final Map<Device, DeviceStatus> deviceUndo = new LinkedHashMap<>();
    /** Rooms whose setpoint this scenario changed, with the previous value. */
    private final Map<Room, Double> setpointUndo = new LinkedHashMap<>();

    protected AbstractScenario(String id, String title, String description, List<String> effects,
                               String category, int durationMinutes, int order) {
        this.id = id;
        this.title = title;
        this.description = description;
        this.effects = List.copyOf(effects);
        this.category = category;
        this.duration = durationMinutes;
        this.order = order;
    }

    @Override public String id() { return id; }
    @Override public String title() { return title; }
    @Override public String description() { return description; }
    @Override public List<String> expectedEffects() { return effects; }
    @Override public String category() { return category; }
    @Override public int defaultDurationMinutes() { return duration; }
    @Override public int order() { return order; }

    @Override
    public final void apply(ScenarioContext ctx) {
        clearUndo();
        doApply(ctx);
    }

    protected abstract void doApply(ScenarioContext ctx);

    /** Restores everything recorded through the helper methods, then lets subclasses undo the rest. */
    @Override
    public void revert(ScenarioContext ctx) {
        overridden.forEach(r -> ctx.setOccupancyOverride(r, null));
        ventilated.forEach(r -> ctx.setVentilation(r, 1));
        deviceUndo.forEach(ctx::setDeviceStatus);
        setpointUndo.forEach(ctx::setSetpoint);
        doRevert(ctx);
        clearUndo();
    }

    /** Hook for state not covered by the helpers (weather, evacuation, smart mode). */
    protected void doRevert(ScenarioContext ctx) {}

    // ---- helpers that record their own undo ----

    protected void people(ScenarioContext ctx, Room room, int count) {
        ctx.setOccupancyOverride(room, count);
        overridden.add(room);
    }

    protected void ventilation(ScenarioContext ctx, Room room, double factor) {
        ctx.setVentilation(room, factor);
        ventilated.add(room);
    }

    protected void device(ScenarioContext ctx, Device d, DeviceStatus status) {
        deviceUndo.putIfAbsent(d, d.status);
        ctx.setDeviceStatus(d, status);
    }

    protected void setpoint(ScenarioContext ctx, Room room, double celsius) {
        setpointUndo.putIfAbsent(room, room.setpoint);
        ctx.setSetpoint(room, celsius);
    }

    private void clearUndo() {
        overridden.clear();
        ventilated.clear();
        deviceUndo.clear();
        setpointUndo.clear();
    }
}
