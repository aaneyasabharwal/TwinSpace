package com.example.TwinSpace.sim;

import com.example.TwinSpace.domain.SensorReading;
import com.example.TwinSpace.domain.SensorReadingRepository;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.*;
import java.util.stream.Collectors;
import org.springframework.stereotype.Service;

/** Historical analytics and the building-level power forecast, computed from stored sensor readings. */
@Service
public class AnalyticsService {

    private static final DateTimeFormatter DAY = DateTimeFormatter.ofPattern("EEE d MMM");
    private static final DateTimeFormatter HHMM = DateTimeFormatter.ofPattern("HH:mm");
    /** Readings are taken every 15 simulated minutes. */
    private static final double SAMPLE_HOURS = 0.25;

    private final SensorReadingRepository readings;
    private final TwinEngine engine;

    public AnalyticsService(SensorReadingRepository readings, TwinEngine engine) {
        this.readings = readings;
        this.engine = engine;
    }

    public Dtos.Analytics analytics(Long roomId, int days) {
        days = Math.max(1, Math.min(30, days));
        TwinEngine.Now now = engine.now();
        LocalDateTime from = now.time().toLocalDate().minusDays(days - 1L).atStartOfDay().minusSeconds(1);
        List<SensorReading> rs = roomId == null
                ? readings.findBySimTimeAfterOrderBySimTimeAsc(from)
                : readings.findByRoomIdAndSimTimeAfterOrderBySimTimeAsc(roomId, from);

        Dtos.TwinModel model = engine.model();
        Map<Long, Dtos.RoomDto> roomInfo = new HashMap<>();
        model.floors().forEach(f -> f.rooms().forEach(r -> roomInfo.put(r.id(), r)));

        // Aggregate per timestamp first (building = sum of power/occupancy, mean temperature, max CO2).
        Map<LocalDateTime, List<SensorReading>> byTime = rs.stream()
                .collect(Collectors.groupingBy(r -> r.simTime, TreeMap::new, Collectors.toList()));
        record Agg(LocalDateTime t, double powerKw, int occ, double temp, int co2) {}
        List<Agg> aggs = new ArrayList<>();
        byTime.forEach((t, list) -> aggs.add(new Agg(t,
                list.stream().mapToDouble(r -> r.powerW).sum() / 1000,
                list.stream().mapToInt(r -> r.occupancy).sum(),
                list.stream().mapToDouble(r -> r.temperature).average().orElse(0),
                list.stream().mapToInt(r -> r.co2).max().orElse(0))));

        List<Dtos.HourStat> hourly = new ArrayList<>();
        for (int h = 0; h < 24; h++) {
            final int hour = h;
            List<Agg> in = aggs.stream().filter(a -> a.t().getHour() == hour).toList();
            if (in.isEmpty()) {
                hourly.add(new Dtos.HourStat(h, 0, 0, 0, 0));
                continue;
            }
            hourly.add(new Dtos.HourStat(h, r1(in.stream().mapToDouble(Agg::temp).average().orElse(0)),
                    r1(in.stream().mapToInt(Agg::occ).average().orElse(0)),
                    r1(in.stream().mapToDouble(Agg::powerKw).average().orElse(0)),
                    (int) in.stream().mapToInt(Agg::co2).average().orElse(0)));
        }

        Map<LocalDate, List<Agg>> byDay = aggs.stream()
                .collect(Collectors.groupingBy(a -> a.t().toLocalDate(), TreeMap::new, Collectors.toList()));
        List<Dtos.DayStat> daily = new ArrayList<>();
        byDay.forEach((d, list) -> daily.add(new Dtos.DayStat(
                d.format(DAY) + (d.equals(now.time().toLocalDate()) ? " (so far)" : ""),
                r1(list.stream().mapToDouble(Agg::powerKw).sum() * SAMPLE_HOURS),
                r1(list.stream().mapToDouble(Agg::powerKw).max().orElse(0)),
                r1(list.stream().mapToDouble(Agg::temp).average().orElse(0)),
                r1(list.stream().mapToDouble(Agg::temp).max().orElse(0)),
                list.stream().mapToInt(Agg::co2).max().orElse(0),
                list.stream().mapToInt(Agg::occ).max().orElse(0))));

        // Per-room ranking.
        Map<Long, List<SensorReading>> byRoom = rs.stream().collect(Collectors.groupingBy(r -> r.roomId));
        List<Dtos.RoomRank> ranks = new ArrayList<>();
        byRoom.forEach((id, list) -> {
            Dtos.RoomDto info = roomInfo.get(id);
            if (info == null) return;
            double energy = list.stream().mapToDouble(r -> r.powerW).sum() / 1000 * SAMPLE_HOURS;
            List<SensorReading> teaching = list.stream()
                    .filter(r -> r.simTime.getHour() >= 9 && r.simTime.getHour() < 17).toList();
            double util = teaching.isEmpty() || info.capacity() == 0 ? 0
                    : teaching.stream().mapToInt(r -> r.occupancy).average().orElse(0) / info.capacity();
            boolean server = "SERVER_ROOM".equals(info.type());
            boolean conditioned = !"UTILITY".equals(info.type());
            double hot = !conditioned ? 0 : list.stream()
                    .filter(r -> server ? r.temperature >= 26 : r.temperature >= 29 && r.occupancy > 0).count() * SAMPLE_HOURS;
            double air = list.stream().filter(r -> r.co2 >= 1000).count() * SAMPLE_HOURS;
            ranks.add(new Dtos.RoomRank(id, info.code(), info.name(), r1(energy), Math.round(util * 1000) / 10.0, hot, air));
        });
        ranks.sort(Comparator.comparingDouble(Dtos.RoomRank::energyKwh).reversed());

        List<String> insights = new ArrayList<>();
        hourly.stream().max(Comparator.comparingDouble(Dtos.HourStat::avgPowerKw)).filter(h -> h.avgPowerKw() > 0)
                .ifPresent(h -> insights.add(String.format("Peak demand is usually around %02d:00 (%.1f kW on average).", h.hour(), h.avgPowerKw())));
        double nightKw = hourly.stream().filter(h -> h.hour() < 6).mapToDouble(Dtos.HourStat::avgPowerKw).average().orElse(0);
        if (nightKw > 0) insights.add(String.format("Overnight base load is %.1f kW (%.0f kWh a night), mostly 24×7 equipment.", nightKw, nightKw * 6));
        ranks.stream().filter(r -> r.hotHours() > 0).max(Comparator.comparingDouble(Dtos.RoomRank::hotHours))
                .ifPresent(r -> insights.add(String.format("%s was too warm for %.1f h. Check its AC capacity and setpoint.", r.name(), r.hotHours())));
        ranks.stream().filter(r -> r.poorAirHours() > 0).max(Comparator.comparingDouble(Dtos.RoomRank::poorAirHours))
                .ifPresent(r -> insights.add(String.format("%s had poor air quality (CO₂ ≥ 1000 ppm) for %.1f h.", r.name(), r.poorAirHours())));
        Set<String> teaching = Set.of("CLASSROOM", "LECTURE_HALL", "SEMINAR_HALL", "COMPUTER_LAB", "SCIENCE_LAB");
        ranks.stream().filter(r -> teaching.contains(roomInfo.get(r.roomId()).type()))
                .min(Comparator.comparingDouble(Dtos.RoomRank::utilisation))
                .ifPresent(r -> insights.add(String.format("%s is the least-used teaching space (%.0f%% average occupancy, 9:00 to 17:00).", r.name(), r.utilisation())));

        String scope = roomId == null ? model.building().name()
                : Optional.ofNullable(roomInfo.get(roomId)).map(Dtos.RoomDto::name).orElse("Room " + roomId);
        return new Dtos.Analytics(scope, days, rs.size(), hourly, daily, ranks, insights);
    }

    /**
     * Building power for the next 6 hours: the historical average for each hour of the day, scaled by how
     * today currently compares with that average (the ratio fades out over the horizon).
     */
    public Dtos.BuildingForecast buildingForecast() {
        TwinEngine.Now now = engine.now();
        Dtos.Analytics a = analytics(null, 7);
        double[] profile = a.hourly().stream().mapToDouble(Dtos.HourStat::avgPowerKw).toArray();
        double baseNow = interp(profile, now.time());
        double ratio = baseNow > 0.1 ? Math.max(0.5, Math.min(2, now.powerKw() / baseNow)) : 1;

        List<Dtos.PowerForecastPoint> pts = new ArrayList<>();
        for (int k = 1; k <= 12; k++) {
            LocalDateTime t = now.time().plusMinutes(30L * k);
            double w = Math.exp(-k / 4.0);
            pts.add(new Dtos.PowerForecastPoint(t.format(HHMM), r1(interp(profile, t) * (1 + (ratio - 1) * w))));
        }
        double rest = 0;
        LocalDateTime t = now.time();
        LocalDateTime midnight = now.time().toLocalDate().plusDays(1).atStartOfDay();
        int k = 0;
        while (t.isBefore(midnight)) {
            double w = Math.exp(-(k++) / 8.0);
            rest += interp(profile, t) * (1 + (ratio - 1) * w) * SAMPLE_HOURS;
            t = t.plusMinutes(15);
        }
        double projected = r1(now.energyKwh() + rest);

        List<String> insights = new ArrayList<>();
        Dtos.PowerForecastPoint peak = pts.stream().max(Comparator.comparingDouble(Dtos.PowerForecastPoint::powerKw)).orElseThrow();
        insights.add(String.format("Expected peak in the next 6 h: %.1f kW around %s.", peak.powerKw(), peak.time()));
        List<Dtos.DayStat> full = a.daily().stream().filter(d -> !d.date().endsWith("(so far)")).toList();
        if (!full.isEmpty()) {
            double typical = full.stream().mapToDouble(Dtos.DayStat::energyKwh).average().orElse(0);
            double diff = typical > 0 ? (projected - typical) / typical * 100 : 0;
            insights.add(String.format("Today is on track for %.0f kWh, %.0f%% %s a typical day (%.0f kWh).",
                    projected, Math.abs(diff), diff >= 0 ? "above" : "below", typical));
        }
        insights.add(String.format("Right now the building draws %.0f%% of what is normal for this time of day.", ratio * 100));
        return new Dtos.BuildingForecast("Hour-of-day historical profile, adjusted to today's level", pts, projected, insights);
    }

    private static double interp(double[] profile, LocalDateTime t) {
        double h = t.getHour() + t.getMinute() / 60.0;
        int i = (int) Math.floor(h) % 24, j = (i + 1) % 24;
        double f = h - Math.floor(h);
        return profile[i] * (1 - f) + profile[j] * f;
    }

    private static double r1(double v) {
        return Math.round(v * 10) / 10.0;
    }
}
