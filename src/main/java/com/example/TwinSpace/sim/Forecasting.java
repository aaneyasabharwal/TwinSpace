package com.example.TwinSpace.sim;

/** Small, dependency-free time-series helpers used for predictions. */
public final class Forecasting {
    private Forecasting() {}

    /**
     * Damped Holt (double exponential) smoothing.
     *
     * @param y     evenly spaced observations, oldest first (at least 2)
     * @param h     number of steps to forecast
     * @param alpha level smoothing (0..1)
     * @param beta  trend smoothing (0..1)
     * @param phi   trend damping (0..1); below 1 the trend flattens out over the horizon
     */
    public static double[] holt(double[] y, int h, double alpha, double beta, double phi) {
        double[] out = new double[h];
        if (y.length == 0) return out;
        if (y.length == 1) {
            java.util.Arrays.fill(out, y[0]);
            return out;
        }
        double level = y[0], trend = y[1] - y[0];
        for (int i = 1; i < y.length; i++) {
            double prev = level;
            level = alpha * y[i] + (1 - alpha) * (prev + phi * trend);
            trend = beta * (level - prev) + (1 - beta) * phi * trend;
        }
        double damp = 0, p = 1;
        for (int k = 0; k < h; k++) {
            p *= phi;
            damp += p;
            out[k] = level + damp * trend;
        }
        return out;
    }
}
