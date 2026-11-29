package com.example.TwinSpace.sim.model;

import static org.junit.jupiter.api.Assertions.*;

import com.example.TwinSpace.domain.DeviceType;
import java.time.LocalDateTime;
import org.junit.jupiter.api.Test;

/** The physics must move readings in the right direction for the right reason. */
class EnvironmentModelTest {

    private static final double AREA = 1.0;

    @Test
    void runningAcCoolsTowardsSetpointAndReportsLoad() {
        EnvironmentModel.Thermal t = EnvironmentModel.temperature(30, 34, 3, AREA, 2, 24, 1, 2);
        assertTrue(t.temperature() < 30, "AC should cool the room");
        assertTrue(t.temperature() >= 24, "AC never cools below its setpoint");
        assertTrue(t.acLoad() > 0 && t.acLoad() <= 1);
    }

    @Test
    void withoutAcTheRoomDriftsTowardsOutdoor() {
        double temp = 24;
        for (int i = 0; i < 300; i++) temp = EnvironmentModel.temperature(temp, 35, 0, AREA, 0, 24, 1, 2).temperature();
        assertEquals(35, temp, 0.5);
    }

    @Test
    void occupantsAndEquipmentWarmTheRoom() {
        double quiet = EnvironmentModel.temperature(26, 26, 0, AREA, 0, 24, 1, 5).temperature();
        double busy = EnvironmentModel.temperature(26, 26, 8, AREA, 0, 24, 1, 5).temperature();
        assertTrue(busy > quiet);
    }

    @Test
    void acAtSetpointDoesNoWork() {
        EnvironmentModel.Thermal t = EnvironmentModel.temperature(24, 24, 0, AREA, 1, 24, 1, 1);
        assertEquals(0, t.acLoad(), 1e-9);
    }

    @Test
    void co2RisesWithPeopleAndFallsWithoutThem() {
        double exchange = EnvironmentModel.airExchange(false, 1);
        double co2 = 420;
        for (int i = 0; i < 60; i++) co2 = EnvironmentModel.co2(co2, 50, AREA, exchange, 2, 0);
        // Equilibrium for 50 people in this room is 420 + 50 * 0.45 / 0.06 = 795 ppm.
        assertEquals(795, co2, 10, "a full room approaches its CO2 equilibrium");
        for (int i = 0; i < 200; i++) co2 = EnvironmentModel.co2(co2, 0, AREA, exchange, 2, 0);
        assertEquals(EnvironmentModel.OUTDOOR_CO2, co2, 5);
    }

    @Test
    void poorVentilationMeansMoreCo2() {
        double good = 420, bad = 420;
        for (int i = 0; i < 60; i++) {
            good = EnvironmentModel.co2(good, 40, AREA, EnvironmentModel.airExchange(false, 1), 2, 0);
            bad = EnvironmentModel.co2(bad, 40, AREA, EnvironmentModel.airExchange(false, 0.15), 2, 0);
        }
        assertTrue(bad > good + 200, "failed ventilation should leave far more CO2: " + bad + " vs " + good);
    }

    @Test
    void fansImproveAirExchange() {
        assertTrue(EnvironmentModel.airExchange(true, 1) > EnvironmentModel.airExchange(false, 1));
    }

    @Test
    void lightsAddLuxAndDaylightFollowsTheSun() {
        LocalDateTime noon = LocalDateTime.of(2026, 3, 4, 12, 30), night = LocalDateTime.of(2026, 3, 4, 23, 0);
        assertEquals(0, EnvironmentModel.daylight(night));
        assertTrue(EnvironmentModel.daylight(noon) > 0.9);
        assertEquals(380, EnvironmentModel.lux(0, 0.5, true) - EnvironmentModel.lux(0, 0.5, false), 1e-9);
        assertEquals(0, EnvironmentModel.lux(EnvironmentModel.daylight(night), 0.5, false));
    }

    @Test
    void heatwaveOffsetShiftsOutdoorTemperatureExactly() {
        LocalDateTime t = LocalDateTime.of(2026, 3, 4, 15, 0);
        assertEquals(7, EnvironmentModel.outdoorTemperature(t, 7) - EnvironmentModel.outdoorTemperature(t, 0), 1e-9);
        assertTrue(EnvironmentModel.outdoorTemperature(t, 0) > EnvironmentModel.outdoorTemperature(t.withHour(4), 0),
                "afternoon is warmer than early morning");
    }

    @Test
    void humidityStaysWithinPhysicalBoundsAndAcDriesTheAir() {
        assertTrue(EnvironmentModel.humidityTarget(true, 0.5, 1, 0) < EnvironmentModel.humidityTarget(false, 0.5, 1, 0));
        assertTrue(EnvironmentModel.humidityTarget(false, 0.5, 0.15, 0) > EnvironmentModel.humidityTarget(false, 0.5, 1, 0));
        double h = 50;
        for (int i = 0; i < 100; i++) h = EnvironmentModel.humidity(h, 200, 5, 0);
        assertTrue(h <= 95);
    }

    @Test
    void devicePowerFollowsLoad() {
        assertEquals(450, EnvironmentModel.devicePower(DeviceType.AC, 1800, 0, 0, 12, 0.5, 0), 1e-9);
        assertEquals(1800, EnvironmentModel.devicePower(DeviceType.AC, 1800, 0, 1, 12, 0.5, 0), 1e-9);
        assertTrue(EnvironmentModel.devicePower(DeviceType.COMPUTER, 2400, 1, 0, 12, 0.5, 0)
                > EnvironmentModel.devicePower(DeviceType.COMPUTER, 2400, 0, 0, 12, 0.5, 0));
        assertEquals(400, EnvironmentModel.devicePower(DeviceType.LIGHTING, 400, 0, 0, 12, 0.5, 0), 1e-9);
    }
}
