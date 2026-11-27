package com.example.TwinSpace.sim;

/** An alert raised by the simulation. Mutable; only touched while holding the engine lock. */
final class Alert {
    enum Kind { HIGH_TEMP, CO2, DEVICE_FAULT, ENERGY_WASTE, OVER_CAPACITY, ANOMALY }
    enum Severity { INFO, WARNING, CRITICAL }

    final long id;
    final String key;
    final Kind kind;
    Severity severity;
    final Long roomId;
    final Long deviceId;
    String title;
    String message;
    final String raisedAt;
    String resolvedAt;
    boolean active = true;
    boolean acknowledged;

    Alert(long id, String key, Kind kind, Severity severity, Long roomId, Long deviceId,
          String title, String message, String raisedAt) {
        this.id = id;
        this.key = key;
        this.kind = kind;
        this.severity = severity;
        this.roomId = roomId;
        this.deviceId = deviceId;
        this.title = title;
        this.message = message;
        this.raisedAt = raisedAt;
    }

    Dtos.AlertDto toDto() {
        return new Dtos.AlertDto(id, kind.name(), severity.name(), roomId, deviceId, title, message,
                raisedAt, resolvedAt, active, acknowledged);
    }
}
