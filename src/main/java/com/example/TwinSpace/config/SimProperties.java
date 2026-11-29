package com.example.TwinSpace.config;

import java.time.LocalDate;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * Simulation settings ({@code twinspace.sim.*} in application.properties).
 *
 * @param seed        seed for the simulation's random number generator; the same seed, start date and
 *                    building always produce the same synthetic history
 * @param historyDays days of synthetic history generated on first start (when the database has none)
 * @param startDate   the simulated "today"; empty means the most recent weekday of the real calendar
 * @param tickMs      real milliseconds between simulation ticks
 * @param speed       simulated minutes per tick at start-up (1, 2, 5 or 10)
 * @param paused      start with the live simulation paused (used by tests)
 * @param randomFaults let devices fail at random (rare); turn off for a fully scripted demo
 */
@ConfigurationProperties(prefix = "twinspace.sim")
public record SimProperties(
        @DefaultValue("20260302") long seed,
        @DefaultValue("30") int historyDays,
        LocalDate startDate,
        @DefaultValue("1000") long tickMs,
        @DefaultValue("2") int speed,
        @DefaultValue("false") boolean paused,
        @DefaultValue("true") boolean randomFaults) {

    public SimProperties {
        if (historyDays < 0 || historyDays > 90) throw new IllegalArgumentException("twinspace.sim.history-days must be 0..90");
    }

    /** The simulated "today": the configured start date, or the most recent weekday. */
    public LocalDate liveDay() {
        LocalDate d = startDate != null ? startDate : LocalDate.now();
        while (d.getDayOfWeek().getValue() >= 6) d = d.minusDays(1);
        return d;
    }
}
