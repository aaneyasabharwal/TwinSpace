package com.example.TwinSpace.sim.model;

import static com.example.TwinSpace.sim.model.SimMath.bell;
import static com.example.TwinSpace.sim.model.SimMath.clamp;
import static com.example.TwinSpace.sim.model.SimMath.hash;

import com.example.TwinSpace.domain.DeviceType;
import java.time.LocalDateTime;

/**
 * The simplified physics of the twin. Every method is a pure function of its inputs (random noise is passed
 * in), which keeps the model easy to explain and easy to unit-test.
 *
 * Units: temperature °C, humidity % RH, CO2 ppm, light lux, power W, time step {@code dt} in minutes.
 * "area" is the room's plan size in the engine's normalised units (1.0 is roughly an 80 m² room).
 */
public final class EnvironmentModel {
    private EnvironmentModel() {}

    /** Outdoor CO2 concentration, ppm. */
    public static final double OUTDOOR_CO2 = 420;
    /** Cooling one AC unit can deliver, °C per minute in a room of normalised area 1.0. */
    public static final double AC_COOLING_PER_MIN = 0.22;

    /**
     * Synthetic outdoor temperature: a daily sine wave (coolest around 03:00, warmest around 15:00) around
     * a base that drifts by up to ±2 °C from day to day, plus a scenario offset (e.g. +7 °C heatwave).
     */
    public static double outdoorTemperature(LocalDateTime t, double offset) {
        double h = t.getHour() + t.getMinute() / 60.0;
        double dayDrift = (hash(t.toLocalDate().toEpochDay() * 31L + 7) - 0.5) * 4;
        return 30 + dayDrift + 5 * Math.sin(2 * Math.PI * (h - 9) / 24) + offset;
    }

    /** 0..1 daylight level from sunrise (~06:00) to sunset (~19:00). */
    public static double daylight(LocalDateTime t) {
        double h = t.getHour() + t.getMinute() / 60.0;
        return Math.max(0, Math.sin(Math.PI * (h - 6) / 13));
    }

    /** Result of one thermal step: new temperature and how hard the ACs had to work (0..1). */
    public record Thermal(double temperature, double acLoad) {}

    /**
     * One temperature step: the room drifts towards the outdoor temperature (faster with more fresh air),
     * is warmed by people and equipment, and is cooled by running ACs towards their setpoint.
     *
     * @param heatKw      internal heat gain from people and equipment, kW
     * @param acRunning   number of working ACs switched on
     * @param ventilation fresh-air factor (1 = normal, below 1 = reduced ventilation)
     */
    public static Thermal temperature(double temp, double outdoor, double heatKw, double area, int acRunning,
                                      double setpoint, double ventilation, double dt) {
        temp += (outdoor - temp) * Math.min(1, (0.008 + 0.004 * ventilation) * dt);
        temp += dt * 0.02 * heatKw / area;
        double acLoad = 0;
        if (acRunning > 0) {
            // Each AC removes up to 0.22 °C per minute from a typical (area 1.0) room.
            double capacity = acRunning * AC_COOLING_PER_MIN / area * dt;
            double removal = Math.min(capacity, Math.max(0, temp - setpoint));
            temp -= removal;
            acLoad = capacity > 0 ? removal / capacity : 0;
        }
        return new Thermal(temp, acLoad);
    }

    /** Relative humidity the room settles towards: ACs dry the air, people and poor ventilation add moisture. */
    public static double humidityTarget(boolean acRunning, double occupancyRatio, double ventilation, double outdoorOffset) {
        double target = 68 - (acRunning ? 16 : 0) + 8 * occupancyRatio + 6 * (1 - Math.min(1, ventilation))
                - (outdoorOffset > 0 ? 6 : 0);
        return clamp(target, 25, 90);
    }

    public static double humidity(double current, double target, double dt, double noise) {
        return clamp(current + (target - current) * Math.min(1, 0.05 * dt) + noise, 15, 95);
    }

    /** Fresh-air exchange rate per minute: fans help, the room type and scenarios scale it. */
    public static double airExchange(boolean fansOn, double ventilation) {
        return (fansOn ? 0.08 : 0.06) * ventilation;
    }

    /**
     * CO2 mass balance: each person adds CO2, fresh air pulls the level back towards outdoors. The level
     * moves towards the equilibrium {@code 420 + people * 0.45 / (area * exchange)} at the exchange rate.
     */
    public static double co2(double current, double people, double area, double exchange, double dt, double noise) {
        double equilibrium = OUTDOOR_CO2 + people * 0.45 / (area * Math.max(0.004, exchange));
        double next = current + (equilibrium - current) * Math.min(1, exchange * dt) + noise;
        return clamp(next, 380, 5000);
    }

    /** Light at desk height: daylight through windows plus ceiling lights. */
    public static double lux(double daylight, double daylightFactor, boolean lightsOn) {
        return daylight * 320 * daylightFactor + (lightsOn ? 380 : 0);
    }

    /** Share of an appliance's electrical power that ends up as heat in the room. */
    public static double heatFraction(DeviceType type) {
        return switch (type) {
            case FUME_HOOD -> 0.2;
            case SENSOR, UPS -> 0.3;
            case FAN -> 0.1;
            default -> 0.9;
        };
    }

    /**
     * Electrical draw of a switched-on device in watts.
     *
     * @param occupancyRatio people / capacity
     * @param acLoad         0..1 cooling effort from {@link #temperature}
     * @param uniform        a 0..1 random number (duty cycle of lab equipment)
     * @param gaussian       a standard-normal random number (server load jitter)
     */
    public static double devicePower(DeviceType type, double ratedWatts, double occupancyRatio, double acLoad,
                                     double hour, double uniform, double gaussian) {
        return switch (type) {
            case AC -> ratedWatts * (0.25 + 0.75 * acLoad);
            case COMPUTER -> ratedWatts * (0.35 + 0.65 * Math.min(1, occupancyRatio * 1.4));
            case SERVER_RACK -> ratedWatts * (0.8 + 0.15 * bell(hour, 14, 4) + gaussian * 0.02);
            case LAB_EQUIPMENT, FUME_HOOD, PRINTER_3D -> ratedWatts * (0.55 + 0.45 * uniform);
            default -> ratedWatts;
        };
    }
}
