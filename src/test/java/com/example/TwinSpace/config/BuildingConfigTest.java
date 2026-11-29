package com.example.TwinSpace.config;

import static org.junit.jupiter.api.Assertions.*;

import com.example.TwinSpace.domain.RoomType;
import java.io.ByteArrayInputStream;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.Set;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;

class BuildingConfigTest {

    private static BuildingConfig demo() throws Exception {
        try (InputStream in = BuildingConfigTest.class.getResourceAsStream("/building/demo-building.json")) {
            return BuildingConfigLoader.read(in);
        }
    }

    @Test
    void demoBuildingHasThreeFloorsAndTheRequiredMixOfSpaces() throws Exception {
        BuildingConfig c = demo();
        assertEquals(3, c.floors().size());
        assertTrue(c.roomCount() >= 20 && c.roomCount() <= 25, "20-25 spaces, was " + c.roomCount());
        Set<RoomType> types = c.floors().stream().flatMap(f -> f.rooms().stream()).map(BuildingConfig.RoomConfig::type)
                .collect(Collectors.toSet());
        assertTrue(types.containsAll(Set.of(RoomType.CLASSROOM, RoomType.COMPUTER_LAB, RoomType.OFFICE,
                RoomType.MEETING_ROOM, RoomType.LOBBY)), "classrooms, labs, faculty, meeting and common spaces");
    }

    @Test
    void demoBuildingIsLabelledAsFictional() throws Exception {
        BuildingConfig c = demo();
        assertTrue(c.building().campus().toLowerCase().contains("fictional"));
        assertTrue(c.building().description().contains("SIMULATED"));
    }

    @Test
    void historyIncidentsReferToRealScenarios() throws Exception {
        Set<String> known = Set.of("high-occupancy", "heatwave", "ventilation-failure", "equipment-fault",
                "empty-room-waste", "energy-saving", "emergency-drill");
        demo().historyIncidents().forEach(i -> assertTrue(known.contains(i.scenario()), i.scenario()));
    }

    @Test
    void areaIsComputedFromPlanUnits() {
        assertEquals(115.2, BuildingConfig.areaM2(300, 240, 0.04), 1e-9);
    }

    @Test
    void overlappingRoomsAreRejected() {
        String json = """
                {"building":{"name":"B","campus":"C","description":"D"},"metresPerUnit":0.04,"ceilingHeightM":3,
                 "floors":[{"level":0,"name":"G","rooms":[
                   {"code":"A","name":"A","type":"CLASSROOM","capacity":10,"x":20,"y":20,"w":200,"h":200},
                   {"code":"B","name":"B","type":"CLASSROOM","capacity":10,"x":100,"y":100,"w":200,"h":150}]}]}""";
        var e = assertThrows(IllegalStateException.class,
                () -> BuildingConfigLoader.read(new ByteArrayInputStream(json.getBytes(StandardCharsets.UTF_8))));
        assertTrue(e.getMessage().contains("overlap"));
    }

    @Test
    void duplicateRoomCodesAreRejected() {
        String json = """
                {"building":{"name":"B","campus":"C","description":"D"},"metresPerUnit":0.04,"ceilingHeightM":3,
                 "floors":[{"level":0,"name":"G","rooms":[
                   {"code":"A","name":"A","type":"CLASSROOM","capacity":10,"x":20,"y":20,"w":100,"h":100},
                   {"code":"A","name":"B","type":"CLASSROOM","capacity":10,"x":300,"y":20,"w":100,"h":100}]}]}""";
        assertThrows(IllegalStateException.class,
                () -> BuildingConfigLoader.read(new ByteArrayInputStream(json.getBytes(StandardCharsets.UTF_8))));
    }
}
