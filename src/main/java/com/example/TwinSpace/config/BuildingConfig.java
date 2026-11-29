package com.example.TwinSpace.config;

import com.example.TwinSpace.domain.DeviceType;
import com.example.TwinSpace.domain.RoomType;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * The demo building, loaded from {@code building/demo-building.json}. It describes a FICTIONAL academic
 * block: the layout, capacities, equipment and timetable are illustrative and are not real campus data.
 * Keeping it in a data file means the simulation engine never hard-codes rooms.
 */
public record BuildingConfig(
        BuildingInfo building,
        double metresPerUnit,
        double ceilingHeightM,
        TimetableConfig timetable,
        List<FloorConfig> floors,
        List<HistoryIncident> historyIncidents) {

    public record BuildingInfo(String name, String campus, String description) {}

    public record FloorConfig(int level, String name, List<RoomConfig> rooms) {}

    /** Geometry (x, y, w, h) is in the 1000 x 600 floor-plan grid; the corridor runs through y = 266..334. */
    public record RoomConfig(String code, String name, RoomType type, int capacity,
                             double x, double y, double w, double h, Double setpoint,
                             List<DeviceConfig> devices) {}

    /** Extra equipment for a room. When a room lists devices they replace its type's usual extras. */
    public record DeviceConfig(String name, DeviceType type, Double watts, Boolean on) {}

    /**
     * A controlled anomaly placed in the synthetic history: run scenario {@code scenario} for
     * {@code minutes}, starting {@code daysAgo} days before the live day at time {@code at} (HH:mm).
     */
    public record HistoryIncident(int daysAgo, String at, String scenario, int minutes) {}

    public int roomCount() {
        return floors.stream().mapToInt(f -> f.rooms().size()).sum();
    }

    /** Fails fast on a broken configuration instead of starting a twin with overlapping or duplicate rooms. */
    public BuildingConfig validate() {
        if (building == null || floors == null || floors.isEmpty()) {
            throw new IllegalStateException("Building configuration needs a building and at least one floor");
        }
        Set<String> codes = new HashSet<>();
        Set<Integer> levels = new HashSet<>();
        for (FloorConfig f : floors) {
            if (!levels.add(f.level())) throw new IllegalStateException("Duplicate floor level " + f.level());
            for (RoomConfig r : f.rooms()) {
                if (!codes.add(r.code())) throw new IllegalStateException("Duplicate room code " + r.code());
                if (r.type() == null) throw new IllegalStateException("Room " + r.code() + " has no type");
                if (r.capacity() < 0) throw new IllegalStateException("Room " + r.code() + " has a negative capacity");
                if (r.x() < 12 || r.y() < 12 || r.x() + r.w() > 988 || r.y() + r.h() > 588) {
                    throw new IllegalStateException("Room " + r.code() + " lies outside the floor plan");
                }
                for (RoomConfig o : f.rooms()) {
                    if (o != r && r.x() < o.x() + o.w() && o.x() < r.x() + r.w()
                            && r.y() < o.y() + o.h() && o.y() < r.y() + r.h()) {
                        throw new IllegalStateException("Rooms " + r.code() + " and " + o.code() + " overlap");
                    }
                }
            }
        }
        if (timetable == null) throw new IllegalStateException("Building configuration needs a timetable");
        return this;
    }

    /** Floor area of a room in square metres, from its plan size. */
    public static double areaM2(double w, double h, double metresPerUnit) {
        return Math.round(w * metresPerUnit * h * metresPerUnit * 10) / 10.0;
    }
}
