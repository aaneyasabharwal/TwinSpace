package com.example.TwinSpace.sim;

import static com.example.TwinSpace.sim.model.SimMath.round1;

import com.example.TwinSpace.domain.Device;
import com.example.TwinSpace.domain.DeviceStatus;
import com.example.TwinSpace.domain.DeviceType;
import com.example.TwinSpace.domain.Room;
import com.example.TwinSpace.domain.RoomType;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Function;
import java.util.function.ToDoubleFunction;

/**
 * Short-term forecast for one room over the next hour (5-minute steps). Temperature, CO2 and power use damped
 * Holt (double exponential) smoothing over the last two hours of SIMULATED readings; occupancy follows the
 * room's synthetic timetable, which is known ahead of time. It is a heuristic projection, not a validated model.
 */
final class RoomForecaster {
    private RoomForecaster() {}

    private static final DateTimeFormatter HHMM = DateTimeFormatter.ofPattern("HH:mm");
    static final int STEP_MIN = 5, HORIZON_STEPS = 12, LOOKBACK_STEPS = 24;

    static Dtos.RoomForecast forecast(Room r, RoomTelemetry t, List<Device> devices, LocalDateTime now, long nowEpochMin,
                                      Function<LocalDateTime, Integer> expectedPeople) {
        List<Dtos.RoomPoint> h = new ArrayList<>(t.history);
        double[] temp = resample(h, nowEpochMin, Dtos.RoomPoint::temperature);
        double[] co2 = resample(h, nowEpochMin, Dtos.RoomPoint::co2);
        double[] pow = resample(h, nowEpochMin, Dtos.RoomPoint::power);
        double[] fT = Forecasting.holt(temp, HORIZON_STEPS, 0.5, 0.3, 0.85);
        double[] fC = Forecasting.holt(co2, HORIZON_STEPS, 0.5, 0.3, 0.85);
        double[] fP = Forecasting.holt(pow, HORIZON_STEPS, 0.6, 0.2, 0.8);

        List<Dtos.ForecastPoint> pts = new ArrayList<>();
        int[] occ = new int[HORIZON_STEPS];
        for (int k = 0; k < HORIZON_STEPS; k++) {
            LocalDateTime ft = now.plusMinutes((long) (k + 1) * STEP_MIN);
            occ[k] = expectedPeople.apply(ft);
            pts.add(new Dtos.ForecastPoint(ft.format(HHMM), round1(Math.max(10, Math.min(50, fT[k]))),
                    (int) Math.max(400, fC[k]), occ[k], Math.max(0, Math.round(fP[k]))));
        }

        List<String> insights = new ArrayList<>();
        boolean server = r.type == RoomType.SERVER_ROOM;
        double warnT = server ? Alert.SERVER_TEMP_WARN : Alert.TEMP_WARN;
        Dtos.ForecastPoint end = pts.get(pts.size() - 1);
        boolean acFault = devices.stream().anyMatch(d -> d.type == DeviceType.AC && d.status == DeviceStatus.FAULT);
        if (t.temperature >= warnT && (t.people() > 0 || server)) {
            insights.add(String.format("Already %.1f °C, above the %.0f °C limit. Forecast for %s is %.1f °C%s.",
                    t.temperature, warnT, end.time(), end.temperature(), acFault ? ". An AC is faulty, so repair it first" : ""));
        }
        if (t.co2 >= Alert.CO2_WARN && t.people() > 0) {
            insights.add(String.format("CO₂ is already %d ppm. Forecast for %s is %d ppm. Improve ventilation.",
                    (int) t.co2, end.time(), end.co2()));
        }
        for (Dtos.ForecastPoint p : pts) {
            if (p.temperature() >= warnT && t.temperature < warnT && (p.occupancy() > 0 || server)) {
                insights.add(String.format("Temperature is projected to reach %.1f °C by %s. Pre-cool now or lower the setpoint.",
                        p.temperature(), p.time()));
                break;
            }
        }
        for (Dtos.ForecastPoint p : pts) {
            if (p.co2() >= Alert.CO2_WARN && t.co2 < Alert.CO2_WARN) {
                insights.add("CO₂ is projected to pass 1000 ppm around " + p.time() + ". Open windows or switch on the fans.");
                break;
            }
        }
        int nowOcc = t.people();
        for (int k = 0; k < HORIZON_STEPS; k++) {
            if (nowOcc > 0 && occ[k] == 0) {
                long running = devices.stream().filter(d -> d.isOn() && !d.isEssential()).count();
                insights.add("The timetable shows the room emptying around " + pts.get(k).time()
                        + (running > 0 ? ". " + running + " device" + (running > 1 ? "s" : "") + " can then be switched off." : "."));
                break;
            }
            if (nowOcc == 0 && occ[k] > 0) {
                insights.add("About " + occ[k] + " people are expected from " + pts.get(k).time() + ". Start the AC about 15 minutes before.");
                break;
            }
        }
        if (insights.isEmpty()) insights.add("Conditions should stay within comfort limits for the next hour.");
        return new Dtos.RoomForecast(r.id, "Damped Holt smoothing of the last 2 h (temperature, CO₂, power) + synthetic timetable (occupancy)",
                "Next 60 simulated minutes, 5-minute steps", pts, insights);
    }

    /** Evenly spaced samples (every {@link #STEP_MIN} minutes) ending now, taken from the irregular history. */
    static double[] resample(List<Dtos.RoomPoint> h, long now, ToDoubleFunction<Dtos.RoomPoint> f) {
        double[] out = new double[LOOKBACK_STEPS];
        int j = 0;
        for (int i = 0; i < LOOKBACK_STEPS; i++) {
            long g = now - (long) (LOOKBACK_STEPS - 1 - i) * STEP_MIN;
            while (j + 1 < h.size() && h.get(j + 1).ts() <= g) j++;
            out[i] = h.isEmpty() ? 0 : f.applyAsDouble(h.get(j));
        }
        return out;
    }
}
