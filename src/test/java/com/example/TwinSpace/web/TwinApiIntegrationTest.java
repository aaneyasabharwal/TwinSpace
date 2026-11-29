package com.example.TwinSpace.web;

import static org.hamcrest.Matchers.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

import com.example.TwinSpace.domain.*;
import com.example.TwinSpace.sim.Dtos;
import com.example.TwinSpace.sim.TwinEngine;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.RequestPostProcessor;

/**
 * End-to-end tests through HTTP, security, services, the simulation engine and the H2 database. The test
 * profile (src/test/resources/application.properties) fixes the seed and date, generates 7 days of history and
 * keeps the clock paused, so the only time that passes is what a test asks for with /api/sim/advance.
 */
@SpringBootTest
@AutoConfigureMockMvc
class TwinApiIntegrationTest {

    @Autowired MockMvc mvc;
    @Autowired TwinEngine engine;
    @Autowired SensorReadingRepository readings;
    @Autowired BuildingRepository buildings;
    @Autowired RoomRepository rooms;
    @Autowired DeviceRepository devices;
    @Autowired DataSeeder seeder;

    private static final RequestPostProcessor VIEWER = user("viewer").roles("VIEWER");
    private static final RequestPostProcessor OPERATOR = user("operator").roles("OPERATOR");

    @BeforeEach
    void backToNormal() {
        engine.startScenario("normal-day", null);
        engine.updateSettings(new Dtos.SettingsRequest(null, true, false));
    }

    private Room room(String code) {
        return rooms.findAll().stream().filter(r -> r.code.equals(code)).findFirst().orElseThrow();
    }

    private Dtos.RoomLive live(String code) {
        long id = room(code).id;
        return engine.snapshot().rooms().stream().filter(r -> r.id() == id).findFirst().orElseThrow();
    }

    private List<Dtos.AlertDto> activeAlerts(String kind, String code) {
        long id = room(code).id;
        return engine.snapshot().alerts().stream()
                .filter(a -> a.active() && a.kind().equals(kind) && a.roomId() != null && a.roomId() == id).toList();
    }

    private void advance(int minutes) throws Exception {
        mvc.perform(post("/api/sim/advance").param("minutes", String.valueOf(minutes)).with(OPERATOR).with(csrf()))
                .andExpect(status().isOk());
    }

    private void start(String scenario) throws Exception {
        mvc.perform(post("/api/scenarios/" + scenario + "/start").with(OPERATOR).with(csrf())
                        .contentType(MediaType.APPLICATION_JSON).content("{}"))
                .andExpect(status().isOk());
    }

    // ---------------------------------------------------------------- security

    @Test
    void apiNeedsSignIn() throws Exception {
        mvc.perform(get("/api/twin")).andExpect(status().isUnauthorized());
        mvc.perform(get("/api/auth/demo")).andExpect(status().isOk());
    }

    @Test
    void viewersCanReadButNotControl() throws Exception {
        mvc.perform(get("/api/snapshot").with(VIEWER)).andExpect(status().isOk());
        mvc.perform(post("/api/scenarios/heatwave/start").with(VIEWER).with(csrf())).andExpect(status().isForbidden());
        mvc.perform(post("/api/sim/advance").with(VIEWER).with(csrf())).andExpect(status().isForbidden());
        mvc.perform(get("/api/admin/users").with(OPERATOR)).andExpect(status().isForbidden());
    }

    @Test
    void stateChangesNeedTheCsrfToken() throws Exception {
        mvc.perform(post("/api/scenarios/heatwave/start").with(OPERATOR)).andExpect(status().isForbidden());
    }

    // ---------------------------------------------------------------- model + seed data

    @Test
    void twinModelDescribesTheSimulatedDemoBuilding() throws Exception {
        mvc.perform(get("/api/twin").with(VIEWER))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.dataSource").value("SIMULATED"))
                .andExpect(jsonPath("$.building.campus", containsString("Fictional")))
                .andExpect(jsonPath("$.floors", hasSize(3)))
                .andExpect(jsonPath("$.floors[0].rooms[0].areaM2", greaterThan(10.0)))
                .andExpect(jsonPath("$.floors[0].rooms[0].sensors", hasItem("CO₂")));
    }

    @Test
    void seedingIsIdempotent() throws Exception {
        long b = buildings.count(), r = rooms.count(), d = devices.count();
        seeder.run();
        assertEquals(b, buildings.count());
        assertEquals(r, rooms.count());
        assertEquals(d, devices.count());
    }

    @Test
    void historyWasGeneratedForEveryRoom() {
        long perRoom = 7 * 96; // seven days, a reading every 15 minutes
        assertTrue(readings.count() >= rooms.count() * perRoom, "expected at least " + rooms.count() * perRoom + " readings");
        rooms.findAll().forEach(r -> assertTrue(readings.findTopByRoomIdOrderBySimTimeDesc(r.id).isPresent(), r.code));
    }

    // ---------------------------------------------------------------- analytics + forecasts

    @Test
    void analyticsAreComputedFromStoredReadings() throws Exception {
        mvc.perform(get("/api/analytics").param("days", "7").with(VIEWER))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.dataSource").value("SIMULATED"))
                .andExpect(jsonPath("$.samples", greaterThan(1000)))
                .andExpect(jsonPath("$.hourly", hasSize(24)))
                .andExpect(jsonPath("$.daily", hasSize(7)))
                .andExpect(jsonPath("$.rooms", hasSize((int) rooms.count())))
                .andExpect(jsonPath("$.rooms[0].energyKwh", greaterThan(0.0)));
        mvc.perform(get("/api/analytics").param("days", "5").with(VIEWER)).andExpect(status().isBadRequest());
        mvc.perform(get("/api/analytics").param("days", "abc").with(VIEWER)).andExpect(status().isBadRequest());
        mvc.perform(get("/api/analytics").param("days", "7").param("roomId", String.valueOf(room("101").id)).with(VIEWER))
                .andExpect(status().isOk()).andExpect(jsonPath("$.scope").value("Computer Lab A"))
                .andExpect(jsonPath("$.rooms", hasSize(1)));
    }

    @Test
    void historyIncidentsAppearInAnalytics() throws Exception {
        // The demo configuration has an emergency drill 3 days and a high-occupancy event 6 days before "today".
        mvc.perform(get("/api/analytics").param("days", "7").with(VIEWER))
                .andExpect(jsonPath("$.incidents[*].scenarioId", hasItems("high-occupancy", "emergency-drill")));
    }

    @Test
    void forecastsCoverTheNextHourAndSixHours() throws Exception {
        mvc.perform(get("/api/rooms/" + room("G02").id + "/forecast").with(VIEWER))
                .andExpect(status().isOk()).andExpect(jsonPath("$.points", hasSize(12)))
                .andExpect(jsonPath("$.horizon", containsString("60")));
        mvc.perform(get("/api/forecast").with(VIEWER))
                .andExpect(status().isOk()).andExpect(jsonPath("$.points", hasSize(12)))
                .andExpect(jsonPath("$.projectedDayEnergyKwh", greaterThan(0.0)));
    }

    // ---------------------------------------------------------------- device control

    @Test
    void switchingLightsChangesLightAndPower() throws Exception {
        Room r = room("206");
        Device lights = devices.findByRoomId(r.id).stream().filter(d -> d.type == DeviceType.LIGHTING).findFirst().orElseThrow();
        // Empty the room first: occupants in the simulation switch lights on by themselves.
        mvc.perform(put("/api/rooms/" + r.id + "/occupancy").with(OPERATOR).with(csrf())
                .contentType(MediaType.APPLICATION_JSON).content("{\"value\":0}")).andExpect(status().isOk());
        advance(10);
        assertEquals(0, live("206").occupancy());
        mvc.perform(post("/api/devices/" + lights.id + "/power").with(OPERATOR).with(csrf())
                .contentType(MediaType.APPLICATION_JSON).content("{\"on\":false}")).andExpect(status().isOk());
        advance(5);
        Dtos.RoomLive off = live("206");
        mvc.perform(post("/api/devices/" + lights.id + "/power").with(OPERATOR).with(csrf())
                .contentType(MediaType.APPLICATION_JSON).content("{\"on\":true}")).andExpect(status().isOk());
        advance(5);
        Dtos.RoomLive on = live("206");
        assertTrue(on.lux() > off.lux() + 300, "lights add ~380 lux: " + off.lux() + " -> " + on.lux());
        assertTrue(on.power() >= off.power() + lights.ratedWatts * 0.9, "lights add their rated power");
        assertEquals(DeviceStatus.ON, devices.findById(lights.id).orElseThrow().status, "state is persisted");
        mvc.perform(put("/api/rooms/" + r.id + "/occupancy").with(OPERATOR).with(csrf())
                .contentType(MediaType.APPLICATION_JSON).content("{\"value\":null}")).andExpect(status().isOk());
    }

    @Test
    void faultyDevicesCannotBeSwitchedUntilRepaired() throws Exception {
        Device ac = devices.findByRoomId(room("G06").id).stream().filter(d -> d.type == DeviceType.AC).findFirst().orElseThrow();
        mvc.perform(post("/api/devices/" + ac.id + "/fault").with(OPERATOR).with(csrf())).andExpect(status().isOk());
        assertFalse(activeAlerts("DEVICE_FAULT", "G06").isEmpty());
        mvc.perform(post("/api/devices/" + ac.id + "/power").with(OPERATOR).with(csrf())
                .contentType(MediaType.APPLICATION_JSON).content("{\"on\":true}")).andExpect(status().isConflict());
        mvc.perform(post("/api/devices/" + ac.id + "/repair").with(OPERATOR).with(csrf())).andExpect(status().isOk());
        assertTrue(activeAlerts("DEVICE_FAULT", "G06").isEmpty());
    }

    @Test
    void unknownIdsGive404() throws Exception {
        mvc.perform(get("/api/rooms/99999/history").with(VIEWER)).andExpect(status().isNotFound());
        mvc.perform(post("/api/scenarios/nope/start").with(OPERATOR).with(csrf())).andExpect(status().isNotFound());
    }

    // ---------------------------------------------------------------- scenarios → simulation → alerts

    @Test
    void scenarioCatalogue() throws Exception {
        mvc.perform(get("/api/scenarios").with(VIEWER))
                .andExpect(status().isOk()).andExpect(jsonPath("$", hasSize(8)))
                .andExpect(jsonPath("$[0].id").value("normal-day"))
                .andExpect(jsonPath("$[0].baseline").value(true));
    }

    @Test
    void ventilationFailureRaisesCo2UntilItIsStopped() throws Exception {
        int before = live("101").co2();
        start("ventilation-failure");
        mvc.perform(get("/api/scenarios/status").with(VIEWER)).andExpect(jsonPath("$.active.id").value("ventilation-failure"));
        advance(60);
        Dtos.RoomLive lab = live("101");
        assertEquals(15, lab.ventilationPct());
        assertTrue(lab.co2() > Math.max(before, 1000), "CO2 should pass 1000 ppm, was " + lab.co2());
        assertFalse(activeAlerts("CO2", "101").isEmpty(), "air-quality alert");

        mvc.perform(post("/api/scenarios/stop").with(OPERATOR).with(csrf())).andExpect(status().isOk());
        assertNull(engine.snapshot().scenario());
        assertEquals(100, live("101").ventilationPct());
        mvc.perform(post("/api/scenarios/stop").with(OPERATOR).with(csrf())).andExpect(status().isConflict());
    }

    @Test
    void equipmentFaultOverheatsTheLectureTheatre() throws Exception {
        double before = live("G02").temperature();
        start("equipment-fault");
        assertTrue(devices.findByRoomId(room("G02").id).stream().filter(d -> d.type == DeviceType.AC)
                .allMatch(d -> d.status == DeviceStatus.FAULT));
        assertFalse(activeAlerts("DEVICE_FAULT", "G02").isEmpty());
        advance(90);
        assertTrue(live("G02").temperature() > before + 1, "temperature rises without AC");
        engine.startScenario("normal-day", null);
        assertTrue(devices.findByRoomId(room("G02").id).stream().noneMatch(d -> d.status == DeviceStatus.FAULT), "baseline repairs");
    }

    @Test
    void emptyRoomWasteRaisesAnEnergyWasteAlert() throws Exception {
        start("empty-room-waste");
        advance(45);
        assertEquals(0, live("102").occupancy());
        assertTrue(live("102").power() > 1000);
        assertFalse(activeAlerts("ENERGY_WASTE", "102").isEmpty());
    }

    @Test
    void emptyRoomWasteWorksEvenWhenTheLabIsBusyAtTheStart() throws Exception {
        // Regression: people leaving gradually used to trigger "last person out" and switch everything off.
        Room lab = room("102");
        mvc.perform(put("/api/rooms/" + lab.id + "/occupancy").with(OPERATOR).with(csrf())
                .contentType(MediaType.APPLICATION_JSON).content("{\"value\":40}")).andExpect(status().isOk());
        advance(15);
        assertTrue(live("102").occupancy() > 20, "lab is busy before the scenario starts");
        start("empty-room-waste");
        advance(45);
        assertEquals(0, live("102").occupancy());
        assertTrue(live("102").power() > 1000, "devices stay on in the empty lab, was " + live("102").power() + " W");
        assertFalse(activeAlerts("ENERGY_WASTE", "102").isEmpty());
    }

    @Test
    void highOccupancyRaisesOverCapacityAlerts() throws Exception {
        start("high-occupancy");
        advance(30);
        assertTrue(live("203").occupancy() > room("203").capacity);
        assertFalse(activeAlerts("OVER_CAPACITY", "203").isEmpty());
    }

    @Test
    void emergencyDrillEmptiesTheBuildingAndEndsByItself() throws Exception {
        start("emergency-drill");
        advance(20);
        assertEquals(0, engine.snapshot().summary().occupancy());
        advance(15);
        assertNull(engine.snapshot().scenario(), "the 30-minute drill has finished");
    }

    @Test
    void heatwaveWarmsTheOutdoors() throws Exception {
        double before = engine.snapshot().outdoorTemp();
        start("heatwave");
        advance(5);
        assertTrue(engine.snapshot().outdoorTemp() > before + 5);
    }

    @Test
    void invalidRequestsAreRejected() throws Exception {
        mvc.perform(post("/api/sim/advance").param("minutes", "1000").with(OPERATOR).with(csrf())).andExpect(status().isBadRequest());
        mvc.perform(put("/api/sim").with(OPERATOR).with(csrf()).contentType(MediaType.APPLICATION_JSON).content("{\"speed\":3}"))
                .andExpect(status().isBadRequest());
        mvc.perform(post("/api/scenarios/heatwave/start").with(OPERATOR).with(csrf())
                .contentType(MediaType.APPLICATION_JSON).content("{\"durationMinutes\":-5}")).andExpect(status().isBadRequest());
        mvc.perform(put("/api/sim").with(OPERATOR).with(csrf()).contentType(MediaType.APPLICATION_JSON).content("not json"))
                .andExpect(status().isBadRequest());
    }

    // ---------------------------------------------------------------- assistant

    @Test
    void assistantAnswersFromTwinData() throws Exception {
        mvc.perform(post("/api/assistant").with(VIEWER).with(csrf()).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"question\":\"Is this real sensor data?\"}"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.answer", containsString("SIMULATED")));
        start("heatwave");
        mvc.perform(post("/api/assistant").with(VIEWER).with(csrf()).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"question\":\"Is a scenario running?\"}"))
                .andExpect(jsonPath("$.answer", containsString("Heatwave")));
        mvc.perform(post("/api/assistant").with(VIEWER).with(csrf()).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"question\":\"How is the Chemistry Lab?\"}"))
                .andExpect(jsonPath("$.rooms[0]").value(room("201").id.intValue()));
    }
}
