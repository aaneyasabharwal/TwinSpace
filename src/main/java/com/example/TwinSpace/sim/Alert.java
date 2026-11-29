package com.example.TwinSpace.sim;

/**
 * An alert raised by the simulation. Mutable; only touched while holding the engine lock.
 *
 * Alerts are de-duplicated by {@link #key} (kind + room or device): while a condition persists the same alert
 * is updated rather than a new one raised, and each rule clears with some hysteresis so a reading hovering
 * at a threshold does not flap.
 */
final class Alert {

    /** Alert thresholds, shared with the forecast and analytics code. */
    static final double TEMP_WARN = 29, TEMP_CRIT = 32, SERVER_TEMP_WARN = 26, SERVER_TEMP_CRIT = 30;
    static final double TEMP_CLEAR_MARGIN = 0.7;
    static final int CO2_WARN = 1000, CO2_CRIT = 1500, CO2_CLEAR = 950;
    static final int WASTE_EMPTY_MINUTES = 30;
    /** Below this, devices left on (a fan, a display) are not worth an alert. */
    static final double WASTE_MIN_WATTS = 300;

    enum Kind {
        HIGH_TEMP("High temperature", "Occupied room at 29 °C or above (server room 26 °C); critical at 32 °C "
                + "(server room 30 °C). Clears 0.7 °C below the threshold."),
        CO2("Air quality", "CO₂ at 1000 ppm or above; critical at 1500 ppm. Clears below 950 ppm."),
        DEVICE_FAULT("Device fault", "A device stopped responding. Critical for server-room equipment. "
                + "Clears when the device is repaired."),
        ENERGY_WASTE("Energy waste", "At least 300 W of non-essential devices still on after a room has been empty for 30 "
                + "simulated minutes. Clears when they are switched off or people return."),
        OVER_CAPACITY("Over capacity", "More people in a room than its rated capacity."),
        ANOMALY("Anomaly", "Temperature or CO₂ changing far faster than this room's own recent pattern "
                + "(rolling z-score of the rate of change), not explained by people or devices.");

        final String label;
        final String rule;

        Kind(String label, String rule) {
            this.label = label;
            this.rule = rule;
        }
    }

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
        return new Dtos.AlertDto(id, kind.name(), kind.label, kind.rule, severity.name(), roomId, deviceId, title,
                message, raisedAt, resolvedAt, active, acknowledged);
    }
}
