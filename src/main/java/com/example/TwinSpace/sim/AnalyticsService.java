package com.example.TwinSpace.sim;

import static com.example.TwinSpace.sim.model.SimMath.round1;

import com.example.TwinSpace.domain.ScenarioRunRepository;
import com.example.TwinSpace.domain.SensorReadingRepository;
import java.time.DayOfWeek;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.*;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

/**
 * Historical analytics and the building-level power forecast. Everything here is computed from the SIMULATED
 * readings stored in the database (aggregated in SQL), never from front-end constants.
 */
@Service
public class AnalyticsService {

    private static final DateTimeFormatter DAY = DateTimeFormatter.ofPattern("EEE d MMM");
    private static final DateTimeFormatter HHMM = DateTimeFormatter.ofPattern("HH:mm");
    private static final DateTimeFormatter ISO = DateTimeFormatter.ISO_LOCAL_DATE_TIME;
    /** Readings are taken every 15 simulated minutes. */
    static final double SAMPLE_HOURS = 0.25;
    static final Set<Integer> ALLOWED_DAYS = Set.of(1, 3, 7, 14, 30);

    private final SensorReadingRepository readings;
    private final ScenarioRunRepository runs;
    private final TwinEngine engine;

    public AnalyticsService(SensorReadingRepository readings, ScenarioRunRepository runs, TwinEngine engine) {
        this.readings = readings;
        this.runs = runs;
        this.engine = engine;
    }

    /** One aggregated sample time: building (or room) totals at that moment. */
    record TimeAgg(LocalDateTime t, double powerKw, int occupancy, double temp, int co2, double lux) {}

    @Transactional(readOnly = true)
    public Dtos.Analytics analytics(Long roomId, int days) {
        if (!ALLOWED_DAYS.contains(days)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "days must be one of " + new TreeSet<>(ALLOWED_DAYS));
        }
        TwinEngine.Now now = engine.now();
        LocalDateTime from = now.time().toLocalDate().minusDays(days - 1L).atStartOfDay().minusSeconds(1);

        Dtos.TwinModel model = engine.model();
        Map<Long, Dtos.RoomDto> roomInfo = new HashMap<>();
        model.floors().forEach(f -> f.rooms().forEach(r -> roomInfo.put(r.id(), r)));
        if (roomId != null && !roomInfo.containsKey(roomId)) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "No room " + roomId);
        }

        List<TimeAgg> aggs = readings.aggregateByTime(from, roomId).stream()
                .map(r -> new TimeAgg((LocalDateTime) r[0], num(r[1]) / 1000, (int) num(r[2]), num(r[3]), (int) num(r[4]), num(r[5])))
                .toList();
        long samples = roomId == null ? readings.countBySimTimeAfter(from) : readings.countByRoomIdAndSimTimeAfter(roomId, from);

        List<Dtos.HourStat> hourly = hourly(aggs);
        List<Dtos.DayStat> daily = daily(aggs, now.time().toLocalDate());
        List<Dtos.RoomRank> ranks = ranks(readings.aggregateByRoom(from, roomId), roomInfo);
        List<Dtos.Incident> incidents = runs.findByStartedAtAfterOrderByStartedAtAsc(from).stream()
                .map(TwinEngine::incident).toList();

        String scope = roomId == null ? model.building().name() : roomInfo.get(roomId).name();
        return new Dtos.Analytics(scope, Dtos.DATA_SOURCE, days, samples,
                aggs.isEmpty() ? null : aggs.get(0).t().format(ISO), aggs.isEmpty() ? null : aggs.get(aggs.size() - 1).t().format(ISO),
                hourly, daily, ranks, incidents, insights(hourly, daily, ranks, roomInfo, incidents));
    }

    static List<Dtos.HourStat> hourly(List<TimeAgg> aggs) {
        List<Dtos.HourStat> hourly = new ArrayList<>();
        for (int h = 0; h < 24; h++) {
            final int hour = h;
            List<TimeAgg> in = aggs.stream().filter(a -> a.t().getHour() == hour).toList();
            if (in.isEmpty()) {
                hourly.add(new Dtos.HourStat(h, 0, 0, 0, 0, 0));
                continue;
            }
            hourly.add(new Dtos.HourStat(h, round1(in.stream().mapToDouble(TimeAgg::temp).average().orElse(0)),
                    round1(in.stream().mapToInt(TimeAgg::occupancy).average().orElse(0)),
                    round1(in.stream().mapToDouble(TimeAgg::powerKw).average().orElse(0)),
                    (int) in.stream().mapToInt(TimeAgg::co2).average().orElse(0),
                    (int) in.stream().mapToDouble(TimeAgg::lux).average().orElse(0)));
        }
        return hourly;
    }

    /** Daily totals. Energy = sum of power samples × 0.25 h (each sample stands for 15 minutes). */
    static List<Dtos.DayStat> daily(List<TimeAgg> aggs, LocalDate today) {
        Map<LocalDate, List<TimeAgg>> byDay = new TreeMap<>();
        for (TimeAgg a : aggs) byDay.computeIfAbsent(a.t().toLocalDate(), d -> new ArrayList<>()).add(a);
        List<Dtos.DayStat> daily = new ArrayList<>();
        byDay.forEach((d, list) -> daily.add(new Dtos.DayStat(
                d.format(DAY) + (d.equals(today) ? " (so far)" : ""),
                d.getDayOfWeek() == DayOfWeek.SATURDAY || d.getDayOfWeek() == DayOfWeek.SUNDAY,
                round1(list.stream().mapToDouble(TimeAgg::powerKw).sum() * SAMPLE_HOURS),
                round1(list.stream().mapToDouble(TimeAgg::powerKw).max().orElse(0)),
                round1(list.stream().mapToDouble(TimeAgg::temp).average().orElse(0)),
                round1(list.stream().mapToDouble(TimeAgg::temp).max().orElse(0)),
                list.stream().mapToInt(TimeAgg::co2).max().orElse(0),
                list.stream().mapToInt(TimeAgg::occupancy).max().orElse(0))));
        return daily;
    }

    private static List<Dtos.RoomRank> ranks(List<Object[]> rows, Map<Long, Dtos.RoomDto> roomInfo) {
        List<Dtos.RoomRank> ranks = new ArrayList<>();
        for (Object[] r : rows) {
            Dtos.RoomDto info = roomInfo.get(((Number) r[0]).longValue());
            if (info == null) continue;
            double energy = num(r[2]) / 1000 * SAMPLE_HOURS;
            double teachingSamples = num(r[4]);
            double util = teachingSamples == 0 || info.capacity() == 0 ? 0 : num(r[3]) / teachingSamples / info.capacity();
            boolean server = "SERVER_ROOM".equals(info.type());
            double hot = "UTILITY".equals(info.type()) ? 0 : num(server ? r[6] : r[5]) * SAMPLE_HOURS;
            double air = num(r[7]) * SAMPLE_HOURS;
            ranks.add(new Dtos.RoomRank(info.id(), info.code(), info.name(), info.typeLabel(), round1(energy),
                    Math.round(util * 1000) / 10.0, hot, air, round1(num(r[8])), (int) num(r[9])));
        }
        ranks.sort(Comparator.comparingDouble(Dtos.RoomRank::energyKwh).reversed());
        return ranks;
    }

    private static List<String> insights(List<Dtos.HourStat> hourly, List<Dtos.DayStat> daily, List<Dtos.RoomRank> ranks,
                                         Map<Long, Dtos.RoomDto> roomInfo, List<Dtos.Incident> incidents) {
        List<String> insights = new ArrayList<>();
        hourly.stream().max(Comparator.comparingDouble(Dtos.HourStat::avgPowerKw)).filter(h -> h.avgPowerKw() > 0)
                .ifPresent(h -> insights.add(String.format("Peak demand is usually around %02d:00 (%.1f kW on average).", h.hour(), h.avgPowerKw())));
        double nightKw = hourly.stream().filter(h -> h.hour() < 6).mapToDouble(Dtos.HourStat::avgPowerKw).average().orElse(0);
        if (nightKw > 0) insights.add(String.format("Overnight base load is %.1f kW (%.0f kWh a night), mostly 24×7 equipment.", nightKw, nightKw * 6));
        List<Dtos.DayStat> full = daily.stream().filter(d -> !d.date().endsWith("(so far)")).toList();
        double wk = full.stream().filter(d -> !d.weekend()).mapToDouble(Dtos.DayStat::energyKwh).average().orElse(0);
        double we = full.stream().filter(Dtos.DayStat::weekend).mapToDouble(Dtos.DayStat::energyKwh).average().orElse(0);
        if (wk > 0 && we > 0) insights.add(String.format("A weekday uses %.0f kWh on average, a weekend day %.0f kWh (%.0f%% less).", wk, we, (1 - we / wk) * 100));
        ranks.stream().filter(r -> r.hotHours() > 0).max(Comparator.comparingDouble(Dtos.RoomRank::hotHours))
                .ifPresent(r -> insights.add(String.format("%s was too warm for %.1f h. Check its AC capacity and setpoint.", r.name(), r.hotHours())));
        ranks.stream().filter(r -> r.poorAirHours() > 0).max(Comparator.comparingDouble(Dtos.RoomRank::poorAirHours))
                .ifPresent(r -> insights.add(String.format("%s had poor air quality (CO₂ ≥ 1000 ppm) for %.1f h.", r.name(), r.poorAirHours())));
        Set<String> teaching = Set.of("CLASSROOM", "LECTURE_HALL", "SEMINAR_HALL", "COMPUTER_LAB", "SCIENCE_LAB");
        ranks.stream().filter(r -> teaching.contains(roomInfo.get(r.roomId()).type()))
                .min(Comparator.comparingDouble(Dtos.RoomRank::utilisation))
                .ifPresent(r -> insights.add(String.format("%s is the least-used teaching space (%.0f%% average occupancy, 9:00 to 17:00).", r.name(), r.utilisation())));
        if (!incidents.isEmpty()) insights.add(incidents.size() + " simulated incident" + (incidents.size() > 1 ? "s" : "")
                + " in this period (listed below) explain most of the spikes.");
        return insights;
    }

    /**
     * Building power for the next 6 hours: the historical average for each hour of the day, scaled by how
     * today currently compares with that average (the ratio fades out over the horizon).
     */
    @Transactional(readOnly = true)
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
            pts.add(new Dtos.PowerForecastPoint(t.format(HHMM), round1(interp(profile, t) * (1 + (ratio - 1) * w))));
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
        double projected = round1(now.energyKwh() + rest);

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
        return new Dtos.BuildingForecast("Hour-of-day profile from the last 7 days of simulated readings, adjusted to today's level",
                "Next 6 simulated hours, 30-minute steps", pts, projected, insights);
    }

    static double interp(double[] profile, LocalDateTime t) {
        double h = t.getHour() + t.getMinute() / 60.0;
        int i = (int) Math.floor(h) % 24, j = (i + 1) % 24;
        double f = h - Math.floor(h);
        return profile[i] * (1 - f) + profile[j] * f;
    }

    private static double num(Object o) {
        return o == null ? 0 : ((Number) o).doubleValue();
    }
}
