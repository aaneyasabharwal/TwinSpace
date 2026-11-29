package com.example.TwinSpace.scenario;

import static org.junit.jupiter.api.Assertions.*;

import com.example.TwinSpace.domain.*;
import java.util.*;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/**
 * Scenarios only talk to {@link ScenarioContext}, so they can be tested against a small in-memory fake
 * without Spring or a database. Every scenario must undo exactly what it did.
 */
class ScenarioTest {

    /** A minimal building: a lecture theatre, two computer labs, a classroom, the seminar hall, a library. */
    static final class FakeContext implements ScenarioContext {
        final List<Room> rooms = new ArrayList<>();
        final Map<Room, List<Device>> devices = new LinkedHashMap<>();
        final Map<Room, Integer> overrides = new HashMap<>();
        final Map<Room, Double> ventilation = new HashMap<>();
        double outdoorOffset;
        boolean evacuation, smartMode;
        int baselineResets;
        final List<String> log = new ArrayList<>();

        FakeContext() {
            Floor f = new Floor(new Building("B", "C", "D"), 0, "G");
            add(f, "G02", "Lecture Theatre LT-1", RoomType.LECTURE_HALL, 120);
            add(f, "101", "Computer Lab A", RoomType.COMPUTER_LAB, 60);
            add(f, "102", "Computer Lab B", RoomType.COMPUTER_LAB, 60);
            add(f, "104", "Classroom 104", RoomType.CLASSROOM, 60);
            add(f, "203", "Seminar Hall", RoomType.SEMINAR_HALL, 150);
            add(f, "204", "Central Library", RoomType.LIBRARY, 100);
            add(f, "G05", "Server Room", RoomType.SERVER_ROOM, 2);
        }

        private void add(Floor f, String code, String name, RoomType type, int cap) {
            Room r = new Room(f, code, name, type, cap, 20, 20, 200, 200);
            r.id = (long) rooms.size() + 1;
            r.setpoint = type == RoomType.SERVER_ROOM ? 21 : 24;
            rooms.add(r);
            List<Device> ds = DataSeeder.standardDevices(r);
            long id = devices.values().stream().mapToLong(List::size).sum();
            for (Device d : ds) d.id = ++id;
            devices.put(r, ds);
        }

        Room room(String code) { return roomByCode(code).orElseThrow(); }

        @Override public List<Room> rooms() { return rooms; }
        @Override public List<Device> devices(Room room) { return devices.get(room); }
        @Override public double outdoorOffset() { return outdoorOffset; }
        @Override public void setOutdoorOffset(double c) { outdoorOffset = c; }
        @Override public void setEvacuation(boolean on) { evacuation = on; }
        @Override public boolean smartMode() { return smartMode; }
        @Override public void setSmartMode(boolean on) { smartMode = on; }
        @Override public void setOccupancyOverride(Room r, Integer p) { if (p == null) overrides.remove(r); else overrides.put(r, p); }
        @Override public void setVentilation(Room r, double f) { if (f == 1) ventilation.remove(r); else ventilation.put(r, f); }
        @Override public void setDeviceStatus(Device d, DeviceStatus s) { d.status = s; }
        @Override public void setSetpoint(Room r, double c) { r.setpoint = c; }
        @Override public void resetToBaseline() { baselineResets++; overrides.clear(); ventilation.clear(); outdoorOffset = 0; evacuation = false; }
        @Override public void log(String level, String text) { log.add(text); }

        /** Everything a scenario could have changed, to compare before and after. */
        String fingerprint() {
            StringBuilder b = new StringBuilder();
            b.append(outdoorOffset).append(evacuation).append(smartMode).append(overrides.size()).append(ventilation.size());
            rooms.forEach(r -> b.append(r.code).append(r.setpoint));
            devices.values().forEach(ds -> ds.forEach(d -> b.append(d.id).append(d.status)));
            return b.toString();
        }
    }

    private FakeContext ctx;

    @BeforeEach
    void setUp() {
        ctx = new FakeContext();
    }

    private static List<Scenario> all() {
        return List.of(new NormalDayScenario(), new HighOccupancyScenario(), new HeatwaveScenario(),
                new VentilationFailureScenario(), new EquipmentFaultScenario(), new EmptyRoomWasteScenario(),
                new EnergySavingScenario(), new EmergencyDrillScenario());
    }

    @Test
    void thereAreEightScenariosWithUniqueIdsAndDescriptions() {
        List<Scenario> s = all();
        assertEquals(8, s.size());
        assertEquals(8, s.stream().map(Scenario::id).distinct().count());
        s.forEach(x -> {
            assertFalse(x.description().isBlank());
            assertFalse(x.expectedEffects().isEmpty());
        });
        assertEquals(1, s.stream().filter(Scenario::isBaseline).count());
    }

    @Test
    void everyScenarioRevertsExactlyWhatItChanged() {
        for (Scenario s : all()) {
            if (s.isBaseline()) continue;
            FakeContext c = new FakeContext();
            String before = c.fingerprint();
            s.apply(c);
            assertNotEquals(before, c.fingerprint(), s.id() + " should change something");
            s.revert(c);
            assertEquals(before, c.fingerprint(), s.id() + " should restore the original state");
        }
    }

    @Test
    void heatwaveRaisesOutdoorTemperatureBySevenDegrees() {
        new HeatwaveScenario().apply(ctx);
        assertEquals(7, ctx.outdoorOffset);
    }

    @Test
    void ventilationFailureCutsFreshAirAndFillsTheRooms() {
        new VentilationFailureScenario().apply(ctx);
        assertEquals(VentilationFailureScenario.FAILED_VENTILATION, ctx.ventilation.get(ctx.room("101")));
        assertEquals(VentilationFailureScenario.FAILED_VENTILATION, ctx.ventilation.get(ctx.room("104")));
        assertTrue(ctx.overrides.get(ctx.room("101")) > 0);
    }

    @Test
    void equipmentFaultBreaksEveryAcInTheLectureTheatre() {
        new EquipmentFaultScenario().apply(ctx);
        List<Device> acs = ctx.devices(ctx.room("G02")).stream().filter(d -> d.type == DeviceType.AC).toList();
        assertFalse(acs.isEmpty());
        acs.forEach(d -> assertEquals(DeviceStatus.FAULT, d.status));
        assertEquals(100, ctx.overrides.get(ctx.room("G02")));
    }

    @Test
    void highOccupancyPushesRoomsPastCapacity() {
        new HighOccupancyScenario().apply(ctx);
        Room seminar = ctx.room("203");
        assertTrue(ctx.overrides.get(seminar) > seminar.capacity);
    }

    @Test
    void emptyRoomWasteSwitchesEverythingOnInAnEmptyLabAndPausesSmartMode() {
        ctx.smartMode = true;
        EmptyRoomWasteScenario s = new EmptyRoomWasteScenario();
        s.apply(ctx);
        Room lab = ctx.room("102");
        assertEquals(0, ctx.overrides.get(lab));
        assertFalse(ctx.smartMode);
        assertTrue(ctx.devices(lab).stream().filter(d -> d.type != DeviceType.SENSOR).allMatch(Device::isOn));
        s.revert(ctx);
        assertTrue(ctx.smartMode, "smart mode is restored");
    }

    @Test
    void energySavingRaisesSetpointsButNotInTheServerRoom() {
        new EnergySavingScenario().apply(ctx);
        assertTrue(ctx.smartMode);
        assertEquals(EnergySavingScenario.SAVING_SETPOINT, ctx.room("101").setpoint);
        assertEquals(21, ctx.room("G05").setpoint);
    }

    @Test
    void emergencyDrillEvacuates() {
        new EmergencyDrillScenario().apply(ctx);
        assertTrue(ctx.evacuation);
    }

    @Test
    void normalDayResetsTheBaseline() {
        new NormalDayScenario().apply(ctx);
        assertEquals(1, ctx.baselineResets);
    }

    @Test
    void scenariosFallBackToARoomOfTheSameTypeWhenACodeIsMissing() {
        ctx.rooms.removeIf(r -> r.code.equals("G02"));
        Room other = new Room(ctx.rooms.get(0).floor, "X1", "Other theatre", RoomType.LECTURE_HALL, 90, 0, 0, 100, 100);
        other.id = 99L;
        ctx.rooms.add(other);
        ctx.devices.put(other, DataSeeder.standardDevices(other));
        new EquipmentFaultScenario().apply(ctx);
        assertEquals(90, ctx.overrides.get(other));
    }
}
