package com.example.TwinSpace.sim;

import java.util.ArrayDeque;
import java.util.Deque;

/** Simulated sensor readings and short-term memory for one room. Only touched while holding the engine lock. */
final class RoomTelemetry {
    double temperature;
    double humidity = 55;
    double co2 = 430;
    double occupancy;
    double power;
    double lux;
    double energyKwh;
    /** Simulated minutes the room has been empty. */
    double emptyMinutes;
    /** Scenario head-count; null = follow the timetable. */
    Integer occupancyOverride;
    /** Fresh-air factor: 1 normal, lower when a scenario breaks the ventilation. */
    double ventilation = 1;
    /** Simulated minutes since the anomaly detector last fired for this room. */
    double anomalyQuietMinutes = 999;
    String anomalyText;
    /** Simulated epoch minute of the last on/off change in this room (faults excluded). */
    long lastDeviceChange = Long.MIN_VALUE / 2;
    final Deque<Dtos.RoomPoint> history = new ArrayDeque<>();

    RoomTelemetry(double temperature) {
        this.temperature = temperature;
    }

    int people() {
        return (int) Math.round(occupancy);
    }
}
