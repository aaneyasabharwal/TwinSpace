package com.example.TwinSpace.sim.model;

import com.example.TwinSpace.sim.Dtos.RoomPoint;
import java.util.List;
import java.util.Optional;

/**
 * Statistical anomaly detection: compares the latest rate of change of temperature and CO2 with the room's
 * own recent behaviour (a rolling z-score over the last ~60 samples). It catches what fixed thresholds miss,
 * such as a room heating up unusually fast after an AC failure.
 */
public final class AnomalyDetector {
    private AnomalyDetector() {}

    /** Minimum samples before the detector says anything. */
    public static final int MIN_SAMPLES = 40;
    public static final double TEMP_Z = 5, TEMP_RATE = 0.06;
    public static final double CO2_Z = 6, CO2_RATE = 40;

    /**
     * @param history          recent samples, oldest first, {@code ts} in minutes
     * @param capacity         room capacity (big head-count changes explain a jump, so they are ignored)
     * @param lastDeviceChange epoch minute of the last on/off switch in the room (also explains a jump)
     * @return a human-readable description when the latest change is anomalous
     */
    public static Optional<String> detect(List<RoomPoint> history, int capacity, long lastDeviceChange) {
        int n = history.size();
        if (n < MIN_SAMPLES) return Optional.empty();
        long nowMin = history.get(n - 1).ts();
        if (nowMin - lastDeviceChange < 12) return Optional.empty();
        RoomPoint earlier = history.get(n - 1);
        for (int i = n - 1; i >= 0 && history.get(i).ts() >= nowMin - 10; i--) earlier = history.get(i);
        if (Math.abs(history.get(n - 1).occupancy() - earlier.occupancy()) > Math.max(3, 0.15 * capacity)) {
            return Optional.empty();
        }
        int from = Math.max(1, n - 61);
        double[] dT = new double[n - from], dC = new double[n - from];
        for (int i = from; i < n; i++) {
            double span = Math.max(1, history.get(i).ts() - history.get(i - 1).ts());
            dT[i - from] = (history.get(i).temperature() - history.get(i - 1).temperature()) / span;
            dC[i - from] = (history.get(i).co2() - history.get(i - 1).co2()) / span;
        }
        double zT = zLast(dT, 0.02), zC = zLast(dC, 2);
        double rateT = dT[dT.length - 1], rateC = dC[dC.length - 1];
        if (Math.abs(zT) > TEMP_Z && Math.abs(rateT) >= TEMP_RATE) {
            return Optional.of(String.format("Temperature %s %.2f °C/min, %.1fσ from this room's normal pattern",
                    rateT > 0 ? "rising" : "falling", Math.abs(rateT), Math.abs(zT)));
        }
        if (zC > CO2_Z && rateC >= CO2_RATE) {
            return Optional.of(String.format("CO₂ rising %.0f ppm/min, %.1fσ above this room's normal pattern", rateC, zC));
        }
        return Optional.empty();
    }

    /** z-score of the last element against the preceding ones, with a floor on the standard deviation. */
    public static double zLast(double[] xs, double minSd) {
        int m = xs.length - 1;
        if (m < 1) return 0;
        double mean = 0;
        for (int i = 0; i < m; i++) mean += xs[i];
        mean /= m;
        double var = 0;
        for (int i = 0; i < m; i++) var += (xs[i] - mean) * (xs[i] - mean);
        double sd = Math.max(minSd, Math.sqrt(var / Math.max(1, m - 1)));
        return (xs[m] - mean) / sd;
    }
}
