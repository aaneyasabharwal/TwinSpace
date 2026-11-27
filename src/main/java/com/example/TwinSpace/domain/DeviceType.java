package com.example.TwinSpace.domain;

public enum DeviceType {
    AC("Air conditioner", 1800, true, false),
    LIGHTING("Lighting", 400, true, false),
    FAN("Ceiling fans", 240, true, false),
    PROJECTOR("Projector", 350, false, false),
    SMART_BOARD("Smart board", 200, false, false),
    COMPUTER("Workstations", 2400, false, false),
    SERVER_RACK("Server rack", 3500, false, true),
    UPS("UPS", 600, false, true),
    FUME_HOOD("Fume hood", 900, false, false),
    LAB_EQUIPMENT("Lab equipment", 1200, false, false),
    PRINTER_3D("3D printer", 250, false, false),
    SENSOR("Env. sensor", 5, false, true);

    public final String label;
    public final double defaultWatts;
    /** Devices people switch on for comfort when they enter, and smart mode switches off in empty rooms. */
    public final boolean comfort;
    /** Devices expected to run 24x7. */
    public final boolean alwaysOn;

    DeviceType(String label, double defaultWatts, boolean comfort, boolean alwaysOn) {
        this.label = label;
        this.defaultWatts = defaultWatts;
        this.comfort = comfort;
        this.alwaysOn = alwaysOn;
    }
}
