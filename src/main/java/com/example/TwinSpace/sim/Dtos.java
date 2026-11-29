package com.example.TwinSpace.sim;

import java.util.List;

/**
 * JSON shapes exchanged with the browser. Entities are never serialised directly: these immutable records
 * decide exactly what the API exposes.
 */
public final class Dtos {
    private Dtos() {}

    /** Every payload that carries readings says where they came from. */
    public static final String DATA_SOURCE = "SIMULATED";

    // ---- Static structure of the twin (fetched once) ----
    public record TwinModel(long version, String dataSource, BuildingDto building, List<FloorDto> floors) {}
    public record BuildingDto(long id, String name, String campus, String description) {}
    public record FloorDto(long id, int level, String name, List<RoomDto> rooms) {}
    public record RoomDto(long id, String code, String name, String type, String typeLabel, int capacity,
                          double x, double y, double w, double h, double areaM2, double setpoint,
                          List<String> sensors, List<DeviceDto> devices) {}
    public record DeviceDto(long id, String name, String type, String typeLabel, double ratedWatts, boolean alwaysOn) {}

    // ---- Live state (pushed every tick) ----
    public record Snapshot(long tick, long modelVersion, String dataSource, String simTime, String simDate,
                           double outdoorTemp, Settings settings, ScenarioStatus scenario, Summary summary,
                           List<RoomLive> rooms, List<DeviceLive> devices, List<AlertDto> alerts, List<LogEntry> log) {}
    public record Settings(int speed, boolean paused, boolean smartMode, long seed) {}
    public record Summary(double powerKw, double energyKwh, double avgTemp, int occupancy, int capacity, int avgCo2,
                          int devicesOn, int devicesFault, int devicesTotal, int activeAlerts, int rooms) {}
    public record RoomLive(long id, double temperature, double humidity, int co2, int occupancy, double power,
                           int lux, double setpoint, Integer occupancyOverride, int ventilationPct, String health,
                           double energyKwh) {}
    public record DeviceLive(long id, String status, double watts) {}
    public record AlertDto(long id, String kind, String kindLabel, String rule, String severity, Long roomId,
                           Long deviceId, String title, String message, String raisedAt, String resolvedAt,
                           boolean active, boolean acknowledged) {}
    public record LogEntry(String time, String level, String text) {}

    /** ts = simulated epoch minute. */
    public record RoomPoint(long ts, String time, double temperature, double humidity, int co2, int occupancy,
                            double power, int lux) {}

    // ---- Scenarios ----
    public record ScenarioDto(String id, String title, String description, List<String> expectedEffects,
                              String category, int defaultDurationMinutes, boolean baseline) {}
    /** The scenario currently running; null in a snapshot means normal operation. */
    public record ScenarioStatus(String id, String title, String category, String startedAt, String endsAt,
                                 Integer remainingMinutes, String startedBy) {}
    public record ScenarioRequest(Integer durationMinutes) {}

    // ---- Predictions ----
    public record ForecastPoint(String time, double temperature, int co2, int occupancy, double power) {}
    public record RoomForecast(long roomId, String method, String horizon, List<ForecastPoint> points,
                               List<String> insights) {}
    public record PowerForecastPoint(String time, double powerKw) {}
    public record BuildingForecast(String method, String horizon, List<PowerForecastPoint> points,
                                   double projectedDayEnergyKwh, List<String> insights) {}

    // ---- Historical analytics ----
    public record Analytics(String scope, String dataSource, int days, long samples, String from, String to,
                            List<HourStat> hourly, List<DayStat> daily, List<RoomRank> rooms,
                            List<Incident> incidents, List<String> insights) {}
    public record HourStat(int hour, double avgTemp, double avgOccupancy, double avgPowerKw, int avgCo2, int avgLux) {}
    public record DayStat(String date, boolean weekend, double energyKwh, double peakPowerKw, double avgTemp,
                          double maxTemp, int maxCo2, int peakOccupancy) {}
    public record RoomRank(long roomId, String code, String name, String type, double energyKwh, double utilisation,
                           double hotHours, double poorAirHours, double avgTemp, int maxCo2) {}
    public record Incident(String scenarioId, String title, String source, String startedAt, String endedAt) {}

    // ---- Assistant ----
    public record AskRequest(String question, Long roomId) {}
    public record AskResponse(String answer, List<Long> rooms, List<String> suggestions) {}
    public record BuildingPoint(String time, double powerKw, double avgTemp, int occupancy, double outdoorTemp) {}

    // ---- Requests ----
    public record PowerRequest(boolean on) {}
    public record ValueRequest(Double value) {}
    public record SettingsRequest(Integer speed, Boolean paused, Boolean smartMode) {}
}
