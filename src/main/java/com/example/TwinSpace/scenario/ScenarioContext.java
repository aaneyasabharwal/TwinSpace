package com.example.TwinSpace.scenario;

import com.example.TwinSpace.domain.Device;
import com.example.TwinSpace.domain.DeviceStatus;
import com.example.TwinSpace.domain.Room;
import com.example.TwinSpace.domain.RoomType;
import java.util.List;
import java.util.Optional;

/**
 * The narrow set of levers a scenario may pull on the simulation. The engine implements it; scenarios only
 * ever see this interface, so they cannot reach into the engine's internals (and tests can supply a fake).
 */
public interface ScenarioContext {

    /** Rooms in the building, in a stable order. */
    List<Room> rooms();

    List<Device> devices(Room room);

    default Optional<Room> roomByCode(String code) {
        return rooms().stream().filter(r -> r.code.equalsIgnoreCase(code)).findFirst();
    }

    /** The room with this code, or else the first room of the given type (the building can be edited). */
    default Optional<Room> pick(String code, RoomType fallbackType) {
        return roomByCode(code).or(() -> rooms().stream().filter(r -> r.type == fallbackType).findFirst());
    }

    double outdoorOffset();

    /** Shifts the outdoor temperature (°C) relative to the normal daily curve. */
    void setOutdoorOffset(double celsius);

    void setEvacuation(boolean on);

    boolean smartMode();

    void setSmartMode(boolean on);

    /** Forces a head-count in a room; {@code null} returns the room to its timetable, 0 empties it at once. */
    void setOccupancyOverride(Room room, Integer people);

    /** Fresh-air factor for a room: 1 is normal, 0.15 is a failed air-handling unit. */
    void setVentilation(Room room, double factor);

    void setDeviceStatus(Device device, DeviceStatus status);

    void setSetpoint(Room room, double celsius);

    /** Puts the whole twin back to normal operation: no overrides, faults repaired, normal weather. */
    void resetToBaseline();

    void log(String level, String text);
}
