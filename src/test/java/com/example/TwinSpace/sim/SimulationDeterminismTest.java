package com.example.TwinSpace.sim;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.Mockito.*;

import com.example.TwinSpace.config.BuildingConfig;
import com.example.TwinSpace.config.BuildingConfigLoader;
import com.example.TwinSpace.config.SimProperties;
import com.example.TwinSpace.domain.*;
import com.example.TwinSpace.scenario.*;
import java.io.InputStream;
import java.time.LocalDate;
import java.util.*;
import org.junit.jupiter.api.Test;

/**
 * Runs the real engine (no Spring, repositories mocked) to show that the synthetic history is reproducible:
 * the same seed gives identical readings, a different seed gives different ones.
 */
class SimulationDeterminismTest {

    private static final LocalDate DAY = LocalDate.of(2026, 3, 4);

    /** Every reading the engine wrote, as text. */
    private static List<String> run(long seed, int historyDays) throws Exception {
        BuildingConfig config;
        try (InputStream in = SimulationDeterminismTest.class.getResourceAsStream("/building/demo-building.json")) {
            config = BuildingConfigLoader.read(in);
        }
        // Build the entities the way DataSeeder would, with ids assigned in order.
        Building b = new Building(config.building().name(), config.building().campus(), config.building().description());
        b.id = 1L;
        List<Floor> floors = new ArrayList<>();
        List<Room> rooms = new ArrayList<>();
        List<Device> devices = new ArrayList<>();
        long fid = 0, rid = 0, did = 0;
        for (BuildingConfig.FloorConfig fc : config.floors()) {
            Floor f = new Floor(b, fc.level(), fc.name());
            f.id = ++fid;
            floors.add(f);
            for (BuildingConfig.RoomConfig rc : fc.rooms()) {
                Room r = new Room(f, rc.code(), rc.name(), rc.type(), rc.capacity(), rc.x(), rc.y(), rc.w(), rc.h());
                r.id = ++rid;
                r.setpoint = rc.setpoint() != null ? rc.setpoint() : DataSeeder.defaultSetpoint(rc.type());
                rooms.add(r);
                for (Device d : DataSeeder.standardDevices(r, rc.devices())) {
                    d.id = ++did;
                    devices.add(d);
                }
            }
        }

        BuildingRepository buildingRepo = mock(BuildingRepository.class);
        FloorRepository floorRepo = mock(FloorRepository.class);
        RoomRepository roomRepo = mock(RoomRepository.class);
        DeviceRepository deviceRepo = mock(DeviceRepository.class);
        SensorReadingRepository readingRepo = mock(SensorReadingRepository.class);
        ScenarioRunRepository runRepo = mock(ScenarioRunRepository.class);
        HistoryWriter writer = mock(HistoryWriter.class);
        when(buildingRepo.findAll()).thenReturn(List.of(b));
        when(floorRepo.findAllByOrderByLevelNoAsc()).thenReturn(floors);
        when(roomRepo.findAll()).thenReturn(rooms);
        when(deviceRepo.findAll()).thenReturn(devices);
        when(readingRepo.findTopByOrderBySimTimeDesc()).thenReturn(Optional.empty());
        when(runRepo.save(any())).thenAnswer(inv -> inv.getArgument(0));

        List<String> written = new ArrayList<>();
        doAnswer(inv -> {
            List<SensorReading> batch = inv.getArgument(0);
            for (SensorReading r : batch) {
                written.add(r.roomId + "@" + r.simTime + " " + r.temperature + "/" + r.humidity + "/" + r.co2 + "/"
                        + r.occupancy + "/" + r.powerW + "/" + r.lux + "/" + r.devicesOn + "/" + r.scenario);
            }
            return null;
        }).when(writer).write(anyList());

        List<Scenario> scenarios = List.of(new NormalDayScenario(), new HighOccupancyScenario(), new HeatwaveScenario(),
                new VentilationFailureScenario(), new EquipmentFaultScenario(), new EmptyRoomWasteScenario(),
                new EnergySavingScenario(), new EmergencyDrillScenario());
        SimProperties props = new SimProperties(seed, historyDays, DAY, 1000, 2, true, true);
        TwinEngine engine = new TwinEngine(buildingRepo, floorRepo, roomRepo, deviceRepo, readingRepo, runRepo, writer,
                mock(StreamHub.class), props, config, scenarios);
        engine.load();
        return written;
    }

    @Test
    void sameSeedGivesIdenticalHistory() throws Exception {
        List<String> a = run(1234, 3), b = run(1234, 3);
        assertFalse(a.isEmpty());
        assertEquals(a, b);
    }

    @Test
    void differentSeedGivesDifferentHistory() throws Exception {
        assertNotEquals(run(1234, 3), run(99, 3));
    }

    @Test
    void historyCoversEveryRoomEveryFifteenMinutes() throws Exception {
        List<String> readings = run(7, 2);
        // 2 days, then the live morning up to 06:00, then the 90-minute warm-up: one reading per 15 minutes per room.
        int rooms = 23, samples = (2 * 24 * 4) + (6 * 4) + 6;
        assertEquals(rooms * samples, readings.size());
    }

    @Test
    void historyIncidentsAreLabelledInTheReadings() throws Exception {
        // The demo configuration places a heatwave 9 days before the live day.
        List<String> readings = run(5, 10);
        assertTrue(readings.stream().anyMatch(r -> r.endsWith("/heatwave")), "readings taken during the heatwave carry its id");
        assertTrue(readings.stream().anyMatch(r -> r.endsWith("/null")), "normal readings have no scenario");
    }
}
