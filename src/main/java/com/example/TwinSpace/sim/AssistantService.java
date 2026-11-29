package com.example.TwinSpace.sim;

import com.example.TwinSpace.domain.Device;
import com.example.TwinSpace.domain.DeviceStatus;
import java.util.*;
import java.util.stream.Collectors;
import org.springframework.stereotype.Service;

/**
 * Twin Assistant: answers plain-language questions about the building from live, historical and
 * forecast data. Deliberately rule-based (keyword intents over real data) so the platform does not
 * depend on an external AI service; the intent layer could later be swapped for an LLM call.
 */
@Service
public class AssistantService {

    private static final List<String> SUGGESTIONS = List.of(
            "Give me a building summary", "Which rooms need attention?", "Where can we save energy?",
            "Which classrooms are free right now?", "What will power demand look like?", "Is a scenario running?", "Is this real sensor data?");

    private final TwinEngine engine;
    private final AnalyticsService analytics;

    public AssistantService(TwinEngine engine, AnalyticsService analytics) {
        this.engine = engine;
        this.analytics = analytics;
    }

    private record Ctx(Dtos.Snapshot snap, Map<Long, Dtos.RoomDto> rooms, Map<Long, String> floorOf,
                       Map<Long, Dtos.RoomLive> live, Map<Long, Dtos.DeviceLive> devLive) {}

    public Dtos.AskResponse ask(String question, Long contextRoom) {
        String q = question == null ? "" : question.toLowerCase(Locale.ROOT).trim();
        Dtos.TwinModel model = engine.model();
        Dtos.Snapshot snap = engine.snapshot();
        Map<Long, Dtos.RoomDto> rooms = new LinkedHashMap<>();
        Map<Long, String> floorOf = new HashMap<>();
        model.floors().forEach(f -> f.rooms().forEach(r -> { rooms.put(r.id(), r); floorOf.put(r.id(), f.name()); }));
        Ctx c = new Ctx(snap, rooms, floorOf,
                snap.rooms().stream().collect(Collectors.toMap(Dtos.RoomLive::id, r -> r)),
                snap.devices().stream().collect(Collectors.toMap(Dtos.DeviceLive::id, d -> d)));

        Dtos.RoomDto room = findRoom(q, rooms.values());
        if (room == null && contextRoom != null && has(q, "this room", "here", "this lab", "this hall")) room = rooms.get(contextRoom);

        if (q.isEmpty() || q.equals("hi") || q.startsWith("hi ") || has(q, "help", "what can you", "hello")) return help();
        if (has(q, "real data", "real sensor", "is this real", "simulated", "synthetic", "fake", "data source", "where does the data"))
            return dataSource(c);
        if (has(q, "scenario", "what-if", "what if", "simulation running", "heatwave", "drill", "evacuat")) return scenario(c);
        if (has(q, "predict", "forecast", "will ", "next hour", "later", "expect", "tomorrow", "going to")) return forecast(c, room);
        if (room != null) return roomReport(c, room);
        if (has(q, "anomal", "unusual", "abnormal", "strange")) return alerts(c, "ANOMALY");
        if (has(q, "fault", "broken", "repair", "maintenance", "not working", "failed")) return faults(c);
        if (has(q, "alert", "problem", "issue", "attention", "wrong", "critical", "warning")) return alerts(c, null);
        if (has(q, "save", "saving", "waste", "reduce", "efficien", "recommend", "suggest", "optimi")) return savings(c);
        if (has(q, "energy", "power", "electric", "consum", "bill", "kwh", "kw")) return energy(c);
        if (has(q, "co2", "co₂", "air", "ventilat", "stuffy")) return air(c);
        if (has(q, "hot", "warm", "temperature", "cool", "cold", "ac ", "comfort")) return temperature(c);
        if (has(q, "free", "available", "empty", "vacant")) return free(c);
        if (has(q, "busy", "crowd", "occup", "people", "full")) return busy(c);
        if (has(q, "pattern", "history", "trend", "usually", "typical", "analytics", "yesterday")) return history();
        if (has(q, "summary", "overview", "status", "how is", "how's", "building")) return summary(c);
        Dtos.AskResponse s = summary(c);
        return new Dtos.AskResponse("I'm not sure what you mean, so here is a building summary.\n\n" + s.answer(),
                s.rooms(), SUGGESTIONS);
    }

    // ------------------------------------------------------------------ intents

    private Dtos.AskResponse help() {
        return new Dtos.AskResponse("""
                I'm the Twin Assistant. I answer questions using the twin's live sensors, stored history and forecasts. For example:
                • Overall status, alerts, anomalies and faulty devices
                • The hottest rooms, air quality, and the busiest or free rooms
                • Energy use, where energy is being wasted, and recommendations
                • Forecasts for the building or a specific room ("Will Lecture Theatre LT-1 get too warm?")
                • Which what-if scenario is running, and where the (simulated) data comes from
                • Any room by name or code, e.g. "How is the Chemistry Lab?" or "G05\"""",
                List.of(), SUGGESTIONS);
    }

    private Dtos.AskResponse dataSource(Ctx c) {
        return new Dtos.AskResponse(String.format("""
                Everything in TwinSpace is SIMULATED. The building is a fictional, Thapar-inspired academic block and is not \
                real TIET infrastructure. Readings come from a seeded simulation model (seed %d): occupancy follows a synthetic \
                timetable, and temperature, humidity, CO₂, light and power are calculated from occupancy, weather, ventilation \
                and the devices that are switched on. The 30 days of history were generated by the same model and include a few \
                deliberate incidents, so that analytics have something to find.""", c.snap.settings().seed()),
                List.of(), SUGGESTIONS);
    }

    private Dtos.AskResponse scenario(Ctx c) {
        Dtos.ScenarioStatus s = c.snap.scenario();
        StringBuilder b = new StringBuilder();
        if (s == null) {
            b.append("No scenario is running. The twin is in normal operation and follows the synthetic weekday timetable.\n");
        } else {
            b.append(String.format("Scenario \"%s\" (%s) has been running since %s%s.\n", s.title(), s.category(), s.startedAt(),
                    s.endsAt() == null ? " until someone stops it" : " and ends at " + s.endsAt() + " (" + s.remainingMinutes() + " min left)"));
        }
        b.append("Available what-if scenarios: ").append(engine.scenarios().stream().filter(x -> !x.baseline())
                .map(Dtos.ScenarioDto::title).collect(Collectors.joining(", ")))
                .append(". Operators can start them from the Scenarios page.");
        return new Dtos.AskResponse(b.toString(), List.of(), SUGGESTIONS);
    }

    private Dtos.AskResponse summary(Ctx c) {
        Dtos.Summary s = c.snap.summary();
        long crit = c.snap.alerts().stream().filter(a -> a.active() && a.severity().equals("CRITICAL")).count();
        StringBuilder b = new StringBuilder();
        if (c.snap.scenario() != null) b.append("Scenario running: ").append(c.snap.scenario().title()).append(".\n");
        b.append(String.format("At %s (%s, simulated), outdoors it is %.1f °C.\n", c.snap.simTime(), c.snap.simDate(), c.snap.outdoorTemp()));
        b.append(String.format("• %d of %d seats are in use (%.0f%%).\n", s.occupancy(), s.capacity(), 100.0 * s.occupancy() / s.capacity()));
        b.append(String.format("• Average indoor temperature is %.1f °C. Average CO₂ is %d ppm (%s).\n", s.avgTemp(), s.avgCo2(), co2Label(s.avgCo2())));
        b.append(String.format("• The building draws %.1f kW and has used %.0f kWh today.\n", s.powerKw(), s.energyKwh()));
        b.append(String.format("• %d of %d devices are on and %d are faulty.\n", s.devicesOn(), s.devicesTotal(), s.devicesFault()));
        b.append(s.activeAlerts() == 0 ? "• No active alerts. Everything is within normal limits."
                : String.format("• %d active alert%s, %d of them critical. Ask \"which rooms need attention?\" for details.",
                s.activeAlerts(), s.activeAlerts() == 1 ? "" : "s", crit));
        return new Dtos.AskResponse(b.toString(), List.of(), SUGGESTIONS);
    }

    private Dtos.AskResponse alerts(Ctx c, String kind) {
        List<Dtos.AlertDto> act = c.snap.alerts().stream().filter(Dtos.AlertDto::active)
                .filter(a -> kind == null || a.kind().equals(kind))
                .sorted(Comparator.comparingInt(a -> -sevRank(a.severity()))).toList();
        if (act.isEmpty()) {
            return new Dtos.AskResponse(kind == null ? "No active alerts right now. All rooms are within normal limits."
                    : "The anomaly detector hasn't flagged anything unusual in the last 30 simulated minutes.", List.of(), SUGGESTIONS);
        }
        StringBuilder b = new StringBuilder(act.size() + (kind == null ? " active alert" : " anomaly") + (act.size() > 1 ? "s" : "") + ":\n");
        act.stream().limit(8).forEach(a -> b.append("• [").append(sevName(a.severity())).append("] ").append(a.title())
                .append(": ").append(a.message()).append('\n'));
        if (act.size() > 8) b.append("…and ").append(act.size() - 8).append(" more.");
        return new Dtos.AskResponse(b.toString().trim(), roomIds(act.stream().map(Dtos.AlertDto::roomId)), SUGGESTIONS);
    }

    private Dtos.AskResponse faults(Ctx c) {
        Map<Long, List<Device>> dbr = engine.devicesByRoomView();
        List<String> lines = new ArrayList<>();
        List<Long> ids = new ArrayList<>();
        dbr.forEach((rid, ds) -> ds.stream().filter(d -> d.status == DeviceStatus.FAULT).forEach(d -> {
            lines.add("• " + d.name + " in " + c.rooms.get(rid).name() + " (" + c.floorOf.get(rid) + ")");
            ids.add(rid);
        }));
        if (lines.isEmpty()) return new Dtos.AskResponse("No faulty devices. Every device is responding normally.", List.of(), SUGGESTIONS);
        return new Dtos.AskResponse(lines.size() + " device" + (lines.size() > 1 ? "s need" : " needs") + " maintenance:\n"
                + String.join("\n", lines) + "\nOpen the room and press Repair to send maintenance.", ids.stream().distinct().toList(), SUGGESTIONS);
    }

    private Dtos.AskResponse temperature(Ctx c) {
        List<Dtos.RoomLive> sorted = c.live.values().stream()
                .filter(l -> !c.rooms.get(l.id()).type().equals("UTILITY"))
                .sorted(Comparator.comparingDouble(Dtos.RoomLive::temperature).reversed()).toList();
        StringBuilder b = new StringBuilder("Warmest rooms right now:\n");
        sorted.stream().limit(4).forEach(l -> b.append(String.format("• %s: %.1f °C, %d people, setpoint %.1f °C\n",
                c.rooms.get(l.id()).name(), l.temperature(), l.occupancy(), l.setpoint())));
        Dtos.RoomLive coolest = sorted.get(sorted.size() - 1);
        b.append(String.format("Coolest is %s at %.1f °C. The building average is %.1f °C, against %.1f °C outdoors.",
                c.rooms.get(coolest.id()).name(), coolest.temperature(), c.snap.summary().avgTemp(), c.snap.outdoorTemp()));
        return new Dtos.AskResponse(b.toString(), sorted.stream().limit(4).map(Dtos.RoomLive::id).toList(), SUGGESTIONS);
    }

    private Dtos.AskResponse air(Ctx c) {
        List<Dtos.RoomLive> sorted = c.live.values().stream()
                .sorted(Comparator.comparingInt(Dtos.RoomLive::co2).reversed()).limit(4).toList();
        StringBuilder b = new StringBuilder("Highest CO₂ levels (above 1000 ppm means poor ventilation):\n");
        sorted.forEach(l -> b.append(String.format("• %s: %d ppm (%s), %d people\n", c.rooms.get(l.id()).name(), l.co2(), co2Label(l.co2()), l.occupancy())));
        return new Dtos.AskResponse(b.toString().trim(), sorted.stream().map(Dtos.RoomLive::id).toList(), SUGGESTIONS);
    }

    private Dtos.AskResponse energy(Ctx c) {
        List<Dtos.RoomLive> top = c.live.values().stream()
                .sorted(Comparator.comparingDouble(Dtos.RoomLive::power).reversed()).limit(4).toList();
        Dtos.BuildingForecast f = analytics.buildingForecast();
        StringBuilder b = new StringBuilder(String.format("The building draws %.1f kW and has used %.0f kWh today (about ₹%,.0f at ₹8/kWh).\n",
                c.snap.summary().powerKw(), c.snap.summary().energyKwh(), c.snap.summary().energyKwh() * 8));
        b.append("Biggest loads right now:\n");
        top.forEach(l -> b.append(String.format("• %s: %.1f kW\n", c.rooms.get(l.id()).name(), l.power() / 1000)));
        f.insights().forEach(i -> b.append("• ").append(i).append('\n'));
        return new Dtos.AskResponse(b.toString().trim(), top.stream().map(Dtos.RoomLive::id).toList(), SUGGESTIONS);
    }

    private Dtos.AskResponse savings(Ctx c) {
        Map<Long, List<Device>> dbr = engine.devicesByRoomView();
        List<String> tips = new ArrayList<>();
        List<Long> ids = new ArrayList<>();
        double wasteW = 0;
        for (Dtos.RoomLive l : c.live.values()) {
            if (l.occupancy() > 0) continue;
            List<Device> on = dbr.get(l.id()).stream().filter(d -> d.isOn() && !d.isEssential()).toList();
            if (on.isEmpty()) continue;
            double w = on.stream().mapToDouble(d -> c.devLive.get(d.id).watts()).sum();
            wasteW += w;
            ids.add(l.id());
            tips.add(String.format("• %s is empty but %s %s on (%.1f kW).", c.rooms.get(l.id()).name(),
                    on.stream().map(d -> d.name).collect(Collectors.joining(", ")), on.size() > 1 ? "are" : "is", w / 1000));
        }
        StringBuilder b = new StringBuilder();
        if (tips.isEmpty()) b.append("No devices are running in empty rooms right now.\n");
        else b.append(String.format("About %.1f kW is going to empty rooms right now:\n", wasteW / 1000)).append(String.join("\n", tips)).append('\n');
        if (!c.snap.settings().smartMode()) b.append("• Turn on Smart energy mode to switch off rooms that have been empty for 15 minutes automatically.\n");
        c.live.values().stream().filter(l -> l.setpoint() < 23 && !c.rooms.get(l.id()).type().equals("SERVER_ROOM"))
                .forEach(l -> b.append(String.format("• %s has a %.1f °C setpoint. Each degree warmer saves about 6%% of AC energy.\n", c.rooms.get(l.id()).name(), l.setpoint())));
        b.append("• Open the Analytics view to see each room's energy and how much its space is used.");
        return new Dtos.AskResponse(b.toString().trim(), ids, SUGGESTIONS);
    }

    private Dtos.AskResponse free(Ctx c) {
        List<Dtos.RoomDto> free = c.rooms.values().stream()
                .filter(r -> Set.of("CLASSROOM", "LECTURE_HALL", "SEMINAR_HALL", "COMPUTER_LAB", "SCIENCE_LAB").contains(r.type()))
                .filter(r -> c.live.get(r.id()).occupancy() == 0).toList();
        if (free.isEmpty()) return new Dtos.AskResponse("Every teaching space is in use right now.", List.of(), SUGGESTIONS);
        StringBuilder b = new StringBuilder(free.size() + " teaching space" + (free.size() > 1 ? "s are" : " is") + " free right now:\n");
        free.forEach(r -> b.append(String.format("• %s (%s, %s), seats %d\n", r.name(), r.code(), c.floorOf.get(r.id()), r.capacity())));
        return new Dtos.AskResponse(b.toString().trim(), free.stream().map(Dtos.RoomDto::id).toList(), SUGGESTIONS);
    }

    private Dtos.AskResponse busy(Ctx c) {
        List<Dtos.RoomLive> top = c.live.values().stream().filter(l -> l.occupancy() > 0)
                .sorted(Comparator.comparingDouble((Dtos.RoomLive l) -> (double) l.occupancy() / Math.max(1, c.rooms.get(l.id()).capacity())).reversed())
                .limit(5).toList();
        Dtos.Summary s = c.snap.summary();
        if (top.isEmpty()) return new Dtos.AskResponse("The building is empty right now.", List.of(), SUGGESTIONS);
        StringBuilder b = new StringBuilder(String.format("%d people in the building (%.0f%% of capacity). Fullest rooms:\n", s.occupancy(), 100.0 * s.occupancy() / s.capacity()));
        top.forEach(l -> b.append(String.format("• %s: %d / %d\n", c.rooms.get(l.id()).name(), l.occupancy(), c.rooms.get(l.id()).capacity())));
        return new Dtos.AskResponse(b.toString().trim(), top.stream().map(Dtos.RoomLive::id).toList(), SUGGESTIONS);
    }

    private Dtos.AskResponse forecast(Ctx c, Dtos.RoomDto room) {
        if (room != null) {
            Dtos.RoomForecast f = engine.forecast(room.id());
            Dtos.ForecastPoint last = f.points().get(f.points().size() - 1);
            StringBuilder b = new StringBuilder(String.format("Forecast for %s for the next hour, to %s:\n", room.name(), last.time()));
            b.append(String.format("• Temperature: %.1f → %.1f °C\n", c.live.get(room.id()).temperature(), last.temperature()));
            b.append(String.format("• CO₂: %d → %d ppm\n", c.live.get(room.id()).co2(), last.co2()));
            b.append(String.format("• Occupancy: %d → %d people (from the timetable)\n", c.live.get(room.id()).occupancy(), last.occupancy()));
            f.insights().forEach(i -> b.append("• ").append(i).append('\n'));
            return new Dtos.AskResponse(b.toString().trim(), List.of(room.id()), SUGGESTIONS);
        }
        Dtos.BuildingForecast f = analytics.buildingForecast();
        StringBuilder b = new StringBuilder("Building forecast (from historical hour-of-day patterns, adjusted to today):\n");
        f.insights().forEach(i -> b.append("• ").append(i).append('\n'));
        b.append("Ask about a specific room for a one-hour forecast, e.g. \"Will Lecture Theatre LT-1 get too warm?\"");
        return new Dtos.AskResponse(b.toString(), List.of(), SUGGESTIONS);
    }

    private Dtos.AskResponse history() {
        Dtos.Analytics a = analytics.analytics(null, 7);
        StringBuilder b = new StringBuilder("From " + a.samples() + " stored readings over the last " + a.days() + " days:\n");
        a.insights().forEach(i -> b.append("• ").append(i).append('\n'));
        a.daily().forEach(d -> b.append(String.format("• %s: %.0f kWh, peak %.1f kW, max %.1f °C\n", d.date(), d.energyKwh(), d.peakPowerKw(), d.maxTemp())));
        return new Dtos.AskResponse(b.toString().trim(), List.of(), SUGGESTIONS);
    }

    private Dtos.AskResponse roomReport(Ctx c, Dtos.RoomDto r) {
        Dtos.RoomLive l = c.live.get(r.id());
        List<Device> ds = engine.devicesByRoomView().get(r.id());
        long on = ds.stream().filter(Device::isOn).count();
        List<String> faulty = ds.stream().filter(d -> d.status == DeviceStatus.FAULT).map(d -> d.name).toList();
        StringBuilder b = new StringBuilder(String.format("%s (%s, %s): status %s.\n", r.name(), r.code(), c.floorOf.get(r.id()), sevName(l.health())));
        b.append(String.format("• %.1f °C (setpoint %.1f °C), %.0f%% humidity, CO₂ %d ppm (%s)\n", l.temperature(), l.setpoint(), l.humidity(), l.co2(), co2Label(l.co2())));
        b.append(String.format("• %d / %d people, %d lux\n", l.occupancy(), r.capacity(), l.lux()));
        b.append(String.format("• %d of %d devices on, drawing %.1f kW (%.1f kWh today)\n", on, ds.size(), l.power() / 1000, l.energyKwh()));
        if (!faulty.isEmpty()) b.append("• Faulty: ").append(String.join(", ", faulty)).append('\n');
        c.snap.alerts().stream().filter(a -> a.active() && Objects.equals(a.roomId(), r.id()))
                .forEach(a -> b.append("• Alert: ").append(a.title()).append(" (").append(a.message()).append(")\n"));
        engine.forecast(r.id()).insights().forEach(i -> b.append("• Outlook: ").append(i).append('\n'));
        return new Dtos.AskResponse(b.toString().trim(), List.of(r.id()), SUGGESTIONS);
    }

    // ------------------------------------------------------------------ helpers

    private static Dtos.RoomDto findRoom(String q, Collection<Dtos.RoomDto> rooms) {
        Dtos.RoomDto best = null;
        int bestLen = 0;
        for (Dtos.RoomDto r : rooms) {
            for (String key : List.of(r.name().toLowerCase(Locale.ROOT), r.code().toLowerCase(Locale.ROOT),
                    r.name().toLowerCase(Locale.ROOT).replace(" lab", "").replace("room ", ""))) {
                boolean hit = key.length() <= 4 ? q.matches(".*\\b" + java.util.regex.Pattern.quote(key) + "\\b.*") : q.contains(key);
                if (hit && key.length() > bestLen) {
                    best = r;
                    bestLen = key.length();
                }
            }
        }
        return best;
    }

    private static boolean has(String q, String... words) {
        for (String w : words) if (q.contains(w)) return true;
        return false;
    }

    private static List<Long> roomIds(java.util.stream.Stream<Long> s) {
        return s.filter(Objects::nonNull).distinct().toList();
    }

    private static int sevRank(String s) {
        return switch (s) { case "CRITICAL" -> 3; case "WARNING" -> 2; default -> 1; };
    }

    private static String sevName(String s) {
        return switch (s) { case "CRITICAL" -> "Critical"; case "WARNING" -> "Warning"; case "INFO" -> "Info"; default -> "Normal"; };
    }

    private static String co2Label(int c) {
        return c < 800 ? "good" : c < 1000 ? "fair" : c < 1500 ? "poor" : "very poor";
    }
}
