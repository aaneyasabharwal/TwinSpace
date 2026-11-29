package com.example.TwinSpace.sim.model;

/** Small numeric helpers shared by the simulation models. */
public final class SimMath {
    private SimMath() {}

    /**
     * Deterministic 0..1 value for a seed (SplitMix64 finaliser). Used wherever the simulation needs a value
     * that must be the same every time for the same room / day / hour, such as timetable bookings.
     */
    public static double hash(long seed) {
        long x = seed * 0x9E3779B97F4A7C15L;
        x ^= (x >>> 31);
        x *= 0xBF58476D1CE4E5B9L;
        x ^= (x >>> 29);
        return (x >>> 11) / (double) (1L << 53);
    }

    /** Gaussian bump centred on {@code mu}; 1 at the centre. */
    public static double bell(double x, double mu, double sigma) {
        double z = (x - mu) / sigma;
        return Math.exp(-0.5 * z * z);
    }

    public static double clamp(double v, double lo, double hi) {
        return Math.max(lo, Math.min(hi, v));
    }

    public static double round1(double v) {
        return Math.round(v * 10) / 10.0;
    }
}
