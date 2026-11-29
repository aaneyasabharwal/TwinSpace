package com.example.TwinSpace.sim.model;

import static org.junit.jupiter.api.Assertions.*;

import com.example.TwinSpace.sim.Dtos.RoomPoint;
import com.example.TwinSpace.sim.Forecasting;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

class AnomalyDetectorTest {

    /** A calm room: temperature and CO2 wobble slightly, one sample every 2 minutes. */
    private static List<RoomPoint> calm(int n) {
        List<RoomPoint> h = new ArrayList<>();
        for (int i = 0; i < n; i++) {
            h.add(new RoomPoint(i * 2L, "", 25 + (i % 2) * 0.02, 50, 600 + (i % 3), 20, 1000, 300));
        }
        return h;
    }

    @Test
    void calmRoomIsNotAnomalous() {
        assertTrue(AnomalyDetector.detect(calm(80), 60, Long.MIN_VALUE / 2).isEmpty());
    }

    @Test
    void tooLittleHistoryIsNeverAnomalous() {
        List<RoomPoint> h = calm(AnomalyDetector.MIN_SAMPLES - 2); // one short of the minimum after the jump below
        h.add(new RoomPoint(200, "", 40, 50, 600, 20, 1000, 300));
        assertTrue(AnomalyDetector.detect(h, 60, Long.MIN_VALUE / 2).isEmpty());
    }

    @Test
    void suddenTemperatureRiseIsFlagged() {
        List<RoomPoint> h = calm(80);
        long ts = h.get(h.size() - 1).ts() + 2;
        h.add(new RoomPoint(ts, "", 25.6, 50, 600, 20, 1000, 300));
        var result = AnomalyDetector.detect(h, 60, Long.MIN_VALUE / 2);
        assertTrue(result.isPresent());
        assertTrue(result.get().startsWith("Temperature rising"));
    }

    @Test
    void suddenCo2RiseIsFlagged() {
        List<RoomPoint> h = calm(80);
        long ts = h.get(h.size() - 1).ts() + 2;
        h.add(new RoomPoint(ts, "", 25, 50, 760, 20, 1000, 300));
        assertTrue(AnomalyDetector.detect(h, 60, Long.MIN_VALUE / 2).orElse("").startsWith("CO₂ rising"));
    }

    @Test
    void aJumpExplainedByARecentDeviceSwitchIsIgnored() {
        List<RoomPoint> h = calm(80);
        long ts = h.get(h.size() - 1).ts() + 2;
        h.add(new RoomPoint(ts, "", 25.6, 50, 600, 20, 1000, 300));
        assertTrue(AnomalyDetector.detect(h, 60, ts - 5).isEmpty());
    }

    @Test
    void aJumpExplainedByPeopleArrivingIsIgnored() {
        List<RoomPoint> h = calm(80);
        long ts = h.get(h.size() - 1).ts() + 2;
        h.add(new RoomPoint(ts, "", 25.6, 50, 600, 55, 1000, 300));
        assertTrue(AnomalyDetector.detect(h, 60, Long.MIN_VALUE / 2).isEmpty());
    }

    @Test
    void zScoreUsesAFloorOnTheStandardDeviation() {
        assertEquals(0, AnomalyDetector.zLast(new double[]{1, 1, 1, 1}, 0.5), 1e-9);
        assertEquals(4, AnomalyDetector.zLast(new double[]{0, 0, 0, 2}, 0.5), 1e-9);
    }

    @Test
    void holtFollowsAConstantSeriesAndADampedTrend() {
        double[] flat = Forecasting.holt(new double[]{5, 5, 5, 5}, 3, 0.5, 0.3, 0.85);
        assertArrayEquals(new double[]{5, 5, 5}, flat, 1e-9);
        double[] rising = Forecasting.holt(new double[]{1, 2, 3, 4, 5, 6}, 12, 0.5, 0.3, 0.85);
        assertTrue(rising[0] > 6, "trend continues");
        assertTrue(rising[11] - rising[10] < rising[1] - rising[0], "and is damped");
        assertEquals(0, Forecasting.holt(new double[0], 3, 0.5, 0.3, 0.85)[0]);
    }
}
