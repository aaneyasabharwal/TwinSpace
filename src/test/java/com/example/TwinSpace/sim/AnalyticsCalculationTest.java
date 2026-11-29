package com.example.TwinSpace.sim;

import static org.junit.jupiter.api.Assertions.*;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

/** The arithmetic behind the analytics page, independent of the database. */
class AnalyticsCalculationTest {

    private static final LocalDate FRIDAY = LocalDate.of(2026, 3, 6), SATURDAY = LocalDate.of(2026, 3, 7);

    /** A constant 4 kW building for a whole day, one sample every 15 minutes. */
    private static List<AnalyticsService.TimeAgg> flatDay(LocalDate day, double kw) {
        List<AnalyticsService.TimeAgg> out = new ArrayList<>();
        for (LocalDateTime t = day.atStartOfDay(); t.toLocalDate().equals(day); t = t.plusMinutes(15)) {
            out.add(new AnalyticsService.TimeAgg(t, kw, t.getHour() >= 9 && t.getHour() < 17 ? 10 : 0, 25, 500, 100));
        }
        return out;
    }

    @Test
    void dailyEnergyIsPowerTimesFifteenMinuteSamples() {
        List<AnalyticsService.TimeAgg> aggs = new ArrayList<>(flatDay(FRIDAY, 4));
        aggs.addAll(flatDay(SATURDAY, 2));
        List<Dtos.DayStat> daily = AnalyticsService.daily(aggs, SATURDAY);
        assertEquals(2, daily.size());
        assertEquals(96, daily.get(0).energyKwh(), 1e-9, "4 kW for 24 h = 96 kWh");
        assertFalse(daily.get(0).weekend());
        assertTrue(daily.get(1).weekend());
        assertTrue(daily.get(1).date().endsWith("(so far)"), "today is marked as incomplete");
        assertEquals(10, daily.get(0).peakOccupancy());
    }

    @Test
    void hourlyProfileAveragesEachHourOfTheDay() {
        List<Dtos.HourStat> hourly = AnalyticsService.hourly(flatDay(FRIDAY, 4));
        assertEquals(24, hourly.size());
        assertEquals(4, hourly.get(3).avgPowerKw(), 1e-9);
        assertEquals(0, hourly.get(3).avgOccupancy(), 1e-9);
        assertEquals(10, hourly.get(10).avgOccupancy(), 1e-9);
        assertEquals(500, hourly.get(12).avgCo2());
    }

    @Test
    void hoursWithoutDataAreZeroNotMissing() {
        List<Dtos.HourStat> hourly = AnalyticsService.hourly(List.of());
        assertEquals(24, hourly.size());
        assertTrue(hourly.stream().allMatch(h -> h.avgPowerKw() == 0));
    }

    @Test
    void forecastProfileInterpolatesBetweenHours() {
        double[] profile = new double[24];
        profile[10] = 10;
        profile[11] = 20;
        assertEquals(15, AnalyticsService.interp(profile, LocalDateTime.of(2026, 3, 6, 10, 30)), 1e-9);
        assertEquals(0, AnalyticsService.interp(profile, LocalDateTime.of(2026, 3, 6, 23, 30)), 1e-9, "wraps around midnight");
    }
}
