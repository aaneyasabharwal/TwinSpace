package com.example.TwinSpace.sim;

import com.example.TwinSpace.domain.*;
import com.example.TwinSpace.sim.Alert.Kind;
import com.example.TwinSpace.sim.Alert.Severity;
import java.time.DayOfWeek;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.*;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.http.HttpStatus;

/**
 * The digital twin's simulation core. Holds the in-memory model of the building, advances a simulated
 * clock, and on every tick updates each room's occupancy, temperature, humidity, CO2, light and power,
 * reacts the way occupants (and the optional smart-mode controller) would, and raises / resolves alerts.
 *
 * All state is guarded by {@code this}; snapshots are built under the lock and published after it.
 */
@Service
public class TwinEngine {

    private static final DateTimeFormatter HHMM = DateTimeFormatter.ofPattern("HH:mm");
    private static final DateTimeFormatter DATE = DateTimeFormatter.ofPattern("EEE d MMM");
    private static final int HISTORY = 240;
    private static final int[] SPEEDS = {1, 2, 5, 10};

    private final BuildingRepository buildingRepo;
    private final FloorRepository floorRepo;
    private final RoomRepository roomRepo;
    private final DeviceRepository deviceRepo;
    private final StreamHub hub;
    private final SensorReadingRepository readingRepo;

    private Building building;
    private List<Floor> floors = List.of();
    private final Map<Long, Room> rooms = new LinkedHashMap<>();
    private final Map<Long, Device> devices = new LinkedHashMap<>();
    private final Map<Long, List<Device>> devicesByRoom = new HashMap<>();
    private final Map<Long, RoomTelemetry> telemetry = new HashMap<>();
    private final Map<Long, Double> deviceWatts = new HashMap<>();

    private final List<Alert> alerts = new ArrayList<>();
    private final Map<String, Alert> activeAlerts = new HashMap<>();
    private final Deque<Dtos.LogEntry> log = new ArrayDeque<>();
    private final Deque<Dtos.BuildingPoint> buildingHistory = new ArrayDeque<>();
    private long nextAlertId = 1;

    private final Random rnd = new Random(7);
    private LocalDateTime simTime = LocalDate.now().atTime(7, 30);
    private long tick;
    private double outdoorTemp;
    private double energyKwh;
    private int speed = 2;
    private boolean paused;
    private boolean smartMode;
    private boolean heatwave;
    private boolean evacuation;
    private volatile boolean ready;
    /** Bumped whenever an admin changes the building structure, so clients know to reload the model. */
    private long modelVersion = 1;

    public TwinEngine(BuildingRepository buildingRepo, FloorRepository floorRepo, RoomRepository roomRepo,
                      DeviceRepository deviceRepo, StreamHub hub, SensorReadingRepository readingRepo) {
        this.readingRepo = readingRepo;
        this.buildingRepo = buildingRepo;
        this.floorRepo = floorRepo;
        this.roomRepo = roomRepo;
        this.deviceRepo = deviceRepo;
        this.hub = hub;
    }

    // ------------------------------------------------------------------ lifecycle

    @EventListener(ApplicationReadyEvent.class)
    public synchronized void load() {
        readStructure();
        // Resume the simulated clock after stored history (e.g. on PostgreSQL); otherwise backfill two days
        // of history so analytics and predictions have data to work with from the first page load.
        Optional<SensorReading> latest = readingRepo.findTopByOrderBySimTimeDesc();
        // Start on the most recent weekday so a fresh demo shows a normal teaching day.
        LocalDate day = LocalDate.now();
        while (day.getDayOfWeek() == DayOfWeek.SATURDAY || day.getDayOfWeek() == DayOfWeek.SUNDAY) day = day.minusDays(1);
        LocalDateTime start = day.atTime(7, 30);
        simTime = latest.map(r -> r.simTime.plusMinutes(15)).orElse(start.minusDays(2));
        outdoorTemp = outdoor(simTime);
        for (Room r : rooms.values()) {
            double t = r.type == RoomType.SERVER_ROOM ? r.setpoint + 0.5 : outdoorTemp - 2 + rnd.nextDouble();
            telemetry.put(r.id, new RoomTelemetry(t));
        }
        if (latest.isEmpty()) {
            while (simTime.isBefore(start.minusMinutes(90))) step(5);
        }
        // The backfilled days had no operator: assume maintenance fixed their faults before today starts.
        for (Device d : devices.values()) {
            if (d.status == DeviceStatus.FAULT) {
                setStatus(d, d.isEssential() ? DeviceStatus.ON : DeviceStatus.OFF);
                resolve("F:" + d.id);
            }
        }
        for (int i = 0; i < 45; i++) step(2);
        // Start the live session with a clean log and only the alerts that are still open.
        log.clear();
        alerts.removeIf(a -> !a.active);
        log("info", "Digital twin online: " + rooms.size() + " rooms, " + devices.size() + " devices monitored, "
                + readingRepo.count() + " historical readings");
        ready = true;
        readyLatch.countDown();
    }

    /** (Re)reads the building, floors, rooms and devices from the database into the in-memory model. */
    private void readStructure() {
        building = buildingRepo.findAll().stream().findFirst().orElseThrow();
        floors = floorRepo.findAllByOrderByLevelNoAsc();
        rooms.clear();
        devices.clear();
        devicesByRoom.clear();
        for (Room r : roomRepo.findAll()) {
            rooms.put(r.id, r);
            devicesByRoom.put(r.id, new ArrayList<>());
        }
        for (Device d : deviceRepo.findAll()) {
            devices.put(d.id, d);
            devicesByRoom.get(d.room.id).add(d);
        }
    }

    /**
     * Runs an admin change to the building's structure (building, floors, rooms, devices) while the simulation
     * is held, then reloads the model: new rooms start sensing, removed ones stop and their alerts close.
     * Holding the engine lock matters: otherwise a tick could save a stale copy of a device over the change.
     */
    public synchronized <T> T changeStructure(java.util.function.Supplier<T> change) {
        T result = change.get();
        readStructure();
        telemetry.keySet().retainAll(rooms.keySet());
        deviceWatts.keySet().retainAll(devices.keySet());
        for (Room r : rooms.values()) {
            telemetry.computeIfAbsent(r.id, id -> new RoomTelemetry(
                    r.type == RoomType.SERVER_ROOM ? r.setpoint + 0.5 : outdoorTemp - 2));
        }
        for (Alert a : new ArrayList<>(activeAlerts.values())) {
            boolean gone = (a.roomId != null && !rooms.containsKey(a.roomId))
                    || (a.deviceId != null && !devices.containsKey(a.deviceId));
            if (gone) resolve(a.key);
        }
        modelVersion++;
        return result;
    }

    /** Records an admin action in the activity log. */
    public synchronized void adminLog(String text) {
        log("admin", actor() + " " + text);
    }

    private final java.util.concurrent.CountDownLatch readyLatch = new java.util.concurrent.CountDownLatch(1);

    /** Blocks API callers until the twin has finished loading (requests can arrive before startup completes). */
    public void awaitReady() {
        try {
            if (!readyLatch.await(60, java.util.concurrent.TimeUnit.SECONDS)) {
                throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "Digital twin is still starting");
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "Interrupted");
        }
    }

    @Scheduled(fixedRateString = "${twinspace.sim.tick-ms:1000}")
    public void tick() {
        if (!ready) return;
        Dtos.Snapshot snap;
        synchronized (this) {
            if (!paused) step(speed);
            snap = snapshot();
        }
        hub.publish(snap);
    }

    // ------------------------------------------------------------------ simulation

    private void step(int minutes) {
        double dt = minutes;
        LocalDate before = simTime.toLocalDate();
        simTime = simTime.plusMinutes(minutes);
        if (!simTime.toLocalDate().equals(before)) {
            energyKwh = 0;
            telemetry.values().forEach(t -> t.energyKwh = 0);
            log("info", "New simulated day: " + simTime.format(DATE));
        }
        tick++;
        // Security does a night round at 21:00 and switches off whatever was left on in empty rooms.
        LocalDateTime round = simTime.toLocalDate().atTime(21, 0);
        if (!simTime.minusMinutes(minutes).isAfter(round) && simTime.isAfter(round)) nightRound();
        outdoorTemp = outdoor(simTime);
        double hour = simTime.getHour() + simTime.getMinute() / 60.0;
        double daylight = Math.max(0, Math.sin(Math.PI * (hour - 6) / 13));

        double totalW = 0;
        for (Room r : rooms.values()) {
            RoomTelemetry t = telemetry.get(r.id);
            List<Device> ds = devicesByRoom.get(r.id);

            // Occupancy: people drift toward the timetable-driven target.
            double target;
            if (evacuation) target = 0;
            else if (t.occupancyOverride != null) target = t.occupancyOverride;
            else target = targetOccupancy(r, simTime) * r.capacity;
            double before2 = t.occupancy;
            double alpha = Math.min(1, (evacuation ? 0.6 : 0.25) * dt);
            t.occupancy = Math.max(0, t.occupancy + (target - t.occupancy) * alpha
                    + (target > 0 ? rnd.nextGaussian() * 0.04 * r.capacity * Math.min(1, dt / 4) : 0));
            if (target == 0 && t.occupancy < 0.5) t.occupancy = 0;
            // Only a scenario override can push a room past its rated capacity.
            if (t.occupancyOverride == null) t.occupancy = Math.min(t.occupancy, r.capacity);
            boolean occupied = t.people() > 0;
            boolean justLeft = before2 >= 0.5 && !occupied;
            t.emptyMinutes = occupied ? 0 : t.emptyMinutes + dt;

            occupantBehaviour(r, t, ds, occupied, justLeft);
            if (smartMode && !occupied && t.emptyMinutes >= 15) smartShutdown(r, ds);

            // Random faults (rare): roughly a handful per simulated day across the building.
            for (Device d : ds) {
                if (d.status != DeviceStatus.FAULT && d.type != DeviceType.SENSOR
                        && rnd.nextDouble() < 0.00003 * dt * (d.status == DeviceStatus.ON ? 1.5 : 0.5)) {
                    setStatus(d, DeviceStatus.FAULT);
                    log("alert", "Fault detected: " + d.name + " in " + r.name);
                }
            }

            // Physics.
            double area = r.width * r.height / 50_000.0;
            double equipKw = 0;
            int acRunning = 0;
            for (Device d : ds) {
                if (d.isOn() && d.type != DeviceType.AC) equipKw += d.ratedWatts / 1000.0 * heatFraction(d.type);
                if (d.isOn() && d.type == DeviceType.AC) acRunning++;
            }
            double peopleKw = t.occupancy * 0.1;
            t.temperature += (outdoorTemp - t.temperature) * Math.min(1, 0.012 * dt);
            t.temperature += dt * 0.02 * (equipKw + peopleKw) / area;
            double acLoad = 0;
            if (acRunning > 0) {
                double capacity = acRunning * 0.14 / area * dt;
                double removal = Math.min(capacity, Math.max(0, t.temperature - r.setpoint));
                t.temperature -= removal;
                acLoad = capacity > 0 ? removal / capacity : 0;
            }
            t.temperature += rnd.nextGaussian() * 0.03;

            double humTarget = 68 - (acRunning > 0 ? 16 : 0) + 8 * t.occupancy / Math.max(1, r.capacity);
            t.humidity += (humTarget - t.humidity) * Math.min(1, 0.05 * dt) + rnd.nextGaussian() * 0.2;

            boolean fansOn = ds.stream().anyMatch(d -> d.isOn() && d.type == DeviceType.FAN);
            double vent = fansOn ? 0.08 : 0.06;
            double co2Eq = 420 + t.occupancy * 0.45 / (area * vent);
            t.co2 += (co2Eq - t.co2) * Math.min(1, vent * dt) + rnd.nextGaussian() * 3;

            boolean lightsOn = ds.stream().anyMatch(d -> d.isOn() && d.type == DeviceType.LIGHTING);
            double windows = r.type == RoomType.SERVER_ROOM || r.type == RoomType.UTILITY ? 0.1 : 0.55;
            t.lux = daylight * 320 * windows + (lightsOn ? 380 : 0);

            // Power draw per device.
            double roomW = 0;
            for (Device d : ds) {
                double w = d.isOn() ? devicePower(d, r, t, acLoad) : 0;
                deviceWatts.put(d.id, w);
                roomW += w;
            }
            t.power = roomW;
            t.energyKwh += roomW / 1000.0 * dt / 60.0;
            totalW += roomW;

            t.history.addLast(new Dtos.RoomPoint(epochMin(simTime), simTime.format(HHMM), round1(t.temperature),
                    round1(t.humidity), (int) t.co2, t.people(), Math.round(roomW)));
            if (t.history.size() > HISTORY) t.history.removeFirst();

            detectAnomalies(r, t, dt);
            evaluateRoomAlerts(r, t, ds, occupied);
        }
        energyKwh += totalW / 1000.0 * dt / 60.0;

        // Persist a historical sample every 15 simulated minutes.
        int slotBefore = (simTime.minusMinutes(minutes).getHour() * 60 + simTime.minusMinutes(minutes).getMinute()) / 15;
        int slotNow = (simTime.getHour() * 60 + simTime.getMinute()) / 15;
        if (slotBefore != slotNow) {
            List<SensorReading> batch = new ArrayList<>();
            for (Room r : rooms.values()) {
                RoomTelemetry t = telemetry.get(r.id);
                batch.add(new SensorReading(r.id, simTime, round1(t.temperature), round1(t.humidity), (int) t.co2,
                        t.people(), Math.round(t.power)));
            }
            readingRepo.saveAll(batch);
        }

        Dtos.Summary s = summary();
        buildingHistory.addLast(new Dtos.BuildingPoint(simTime.format(HHMM), s.powerKw(), s.avgTemp(), s.occupancy(),
                round1(outdoorTemp)));
        if (buildingHistory.size() > HISTORY) buildingHistory.removeFirst();
    }

    private double outdoor(LocalDateTime t) {
        double h = t.getHour() + t.getMinute() / 60.0;
        return 30 + 5 * Math.sin(2 * Math.PI * (h - 9) / 24) + (heatwave ? 7 : 0);
    }

    /** Fraction of capacity expected in the room at this time, from a deterministic pseudo-timetable. */
    private double targetOccupancy(Room r, LocalDateTime t) {
        double h = t.getHour() + t.getMinute() / 60.0;
        boolean weekend = t.getDayOfWeek() == DayOfWeek.SATURDAY || t.getDayOfWeek() == DayOfWeek.SUNDAY;
        long slotSeed = r.id * 7919L + t.getDayOfYear() * 131L + t.getHour();
        double slotRand = hash(slotSeed);
        boolean inBreak = t.getMinute() >= 50;
        return switch (r.type) {
            case LECTURE_HALL, CLASSROOM, SEMINAR_HALL -> {
                boolean teaching = !weekend && ((h >= 9 && h < 13) || (h >= 14 && h < 17));
                double chance = r.type == RoomType.SEMINAR_HALL ? 0.3 : 0.72;
                if (!teaching || slotRand > chance) yield 0;
                yield (inBreak ? 0.08 : 1) * (0.55 + 0.4 * hash(slotSeed + 1));
            }
            case COMPUTER_LAB, SCIENCE_LAB -> {
                boolean labHours = !weekend && ((h >= 10 && h < 13) || (h >= 14 && h < 17.5));
                if (!labHours || slotRand > 0.65) yield 0;
                yield (inBreak ? 0.25 : 1) * (0.6 + 0.35 * hash(slotSeed + 2));
            }
            case LIBRARY -> (h >= 8 && h < 20) ? (0.15 + 0.5 * bell(h, 15, 3)) * (weekend ? 0.4 : 1) : 0;
            case OFFICE -> (!weekend && h >= 9 && h < 18) ? (h >= 13 && h < 14 ? 0.3 : 0.75) : (weekend && h >= 10 && h < 13 ? 0.1 : 0);
            case LOBBY -> (h >= 7.5 && h < 20) ? 0.08 + 0.55 * bell(h, 9, 0.4) + 0.5 * bell(h, 13.3, 0.5)
                    + 0.45 * bell(h, 17, 0.4) : 0;
            case UTILITY -> (h >= 8 && h < 18) ? 0.2 + 0.2 * slotRand : 0;
            case SERVER_ROOM -> (!weekend && h >= 10 && h < 17 && slotRand < 0.15) ? 0.5 : 0;
        };
    }

    /** People switch things on when they arrive and sometimes forget to switch them off when they leave. */
    private void occupantBehaviour(Room r, RoomTelemetry t, List<Device> ds, boolean occupied, boolean justLeft) {
        int people = t.people();
        for (Device d : ds) {
            if (d.status == DeviceStatus.FAULT || d.isEssential()) continue;
            if (occupied && d.status == DeviceStatus.OFF) {
                boolean wants = switch (d.type) {
                    case LIGHTING, FAN -> rnd.nextDouble() < 0.5;
                    case AC -> t.temperature > r.setpoint + 1.5 && rnd.nextDouble() < 0.4;
                    case PROJECTOR, SMART_BOARD -> people >= 8 && rnd.nextDouble() < 0.25;
                    case COMPUTER -> people >= (r.type == RoomType.OFFICE ? 1 : 6) && rnd.nextDouble() < 0.4;
                    case LAB_EQUIPMENT, FUME_HOOD, PRINTER_3D -> people >= 3 && rnd.nextDouble() < 0.2;
                    default -> false;
                };
                if (wants) setStatus(d, DeviceStatus.ON);
            } else if (justLeft && d.status == DeviceStatus.ON && rnd.nextDouble() < 0.7) {
                setStatus(d, DeviceStatus.OFF);
            }
        }
    }

    private void smartShutdown(Room r, List<Device> ds) {
        int n = 0;
        for (Device d : ds) {
            if (d.isOn() && !d.isEssential()) {
                setStatus(d, DeviceStatus.OFF);
                n++;
            }
        }
        if (n > 0) log("auto", "Smart mode switched off " + n + " device" + (n > 1 ? "s" : "") + " in empty " + r.name);
    }

    private void nightRound() {
        int n = 0;
        for (Room r : rooms.values()) {
            if (telemetry.get(r.id).people() > 0) continue;
            for (Device d : devicesByRoom.get(r.id)) {
                if (d.isOn() && !d.isEssential()) {
                    setStatus(d, DeviceStatus.OFF);
                    n++;
                }
            }
        }
        if (n > 0) log("auto", "Security night round switched off " + n + " devices left on in empty rooms");
    }

    private double heatFraction(DeviceType type) {
        return switch (type) {
            case FUME_HOOD -> 0.2;
            case SENSOR, UPS -> 0.3;
            case FAN -> 0.1;
            default -> 0.9;
        };
    }

    private double devicePower(Device d, Room r, RoomTelemetry t, double acLoad) {
        double w = d.ratedWatts;
        return switch (d.type) {
            case AC -> w * (0.25 + 0.75 * acLoad);
            case COMPUTER -> w * (0.35 + 0.65 * Math.min(1, t.occupancy / Math.max(1, r.capacity) * 1.4));
            case SERVER_RACK -> w * (0.8 + 0.15 * bell(simTime.getHour(), 14, 4) + rnd.nextGaussian() * 0.02);
            case LAB_EQUIPMENT, FUME_HOOD, PRINTER_3D -> w * (0.55 + 0.45 * rnd.nextDouble());
            default -> w;
        };
    }

    // ------------------------------------------------------------------ alerts

    /**
     * Statistical anomaly detection: compares the latest rate of change of temperature and CO2 against the
     * room's own recent behaviour (rolling z-score over the last ~60 samples). Catches things fixed thresholds
     * miss, such as a room heating up unusually fast after an AC failure.
     */
    private void detectAnomalies(Room r, RoomTelemetry t, double dt) {
        t.anomalyQuietMinutes += dt;
        List<Dtos.RoomPoint> h = new ArrayList<>(t.history);
        int n = h.size();
        if (n < 40) return;
        // Changes explained by someone switching a device or by people arriving/leaving are not anomalies.
        long nowMin = h.get(n - 1).ts();
        if (nowMin - t.lastDeviceChange < 12) return;
        Dtos.RoomPoint earlier = h.get(n - 1);
        for (int i = n - 1; i >= 0 && h.get(i).ts() >= nowMin - 10; i--) earlier = h.get(i);
        if (Math.abs(h.get(n - 1).occupancy() - earlier.occupancy()) > Math.max(3, 0.15 * r.capacity)) return;
        int from = Math.max(1, n - 61);
        double[] dT = new double[n - from], dC = new double[n - from];
        for (int i = from; i < n; i++) {
            double span = Math.max(1, h.get(i).ts() - h.get(i - 1).ts());
            dT[i - from] = (h.get(i).temperature() - h.get(i - 1).temperature()) / span;
            dC[i - from] = (h.get(i).co2() - h.get(i - 1).co2()) / span;
        }
        double zT = zLast(dT, 0.02), zC = zLast(dC, 2);
        double rateT = dT[dT.length - 1], rateC = dC[dC.length - 1];
        String text = null;
        if (Math.abs(zT) > 5 && Math.abs(rateT) >= 0.06) {
            text = String.format("Temperature %s %.2f °C/min — %.1fσ from this room's normal pattern",
                    rateT > 0 ? "rising" : "falling", Math.abs(rateT), Math.abs(zT));
        } else if (zC > 6 && rateC >= 40) {
            text = String.format("CO₂ rising %.0f ppm/min — %.1fσ above this room's normal pattern", rateC, zC);
        }
        if (text != null) {
            t.anomalyQuietMinutes = 0;
            t.anomalyText = text;
        }
    }

    /** z-score of the last element against the preceding ones, with a floor on the standard deviation. */
    private static double zLast(double[] xs, double minSd) {
        int m = xs.length - 1;
        double mean = 0;
        for (int i = 0; i < m; i++) mean += xs[i];
        mean /= m;
        double var = 0;
        for (int i = 0; i < m; i++) var += (xs[i] - mean) * (xs[i] - mean);
        double sd = Math.max(minSd, Math.sqrt(var / Math.max(1, m - 1)));
        return (xs[m] - mean) / sd;
    }

    private void evaluateRoomAlerts(Room r, RoomTelemetry t, List<Device> ds, boolean occupied) {
        String aKey = "A:" + r.id;
        if (t.anomalyQuietMinutes < 30 && t.anomalyText != null) {
            raise(aKey, Kind.ANOMALY, Severity.WARNING, r.id, null, "Anomaly detected in " + r.name, t.anomalyText);
        } else {
            resolve(aKey);
        }

        boolean server = r.type == RoomType.SERVER_ROOM;
        double warnT = server ? 26 : 29, critT = server ? 30 : 32;
        // Rooms without air conditioning (restrooms) cannot be cooled, so comfort alerts would be noise there.
        boolean tempRelevant = (occupied || server) && r.type != RoomType.UTILITY;
        String tKey = "T:" + r.id;
        if (tempRelevant && t.temperature >= warnT) {
            Severity sev = t.temperature >= critT ? Severity.CRITICAL : Severity.WARNING;
            raise(tKey, Kind.HIGH_TEMP, sev, r.id, null, "High temperature in " + r.name,
                    String.format("%.1f °C (threshold %.0f °C)%s", t.temperature, warnT,
                            server ? " — equipment at risk" : " — occupants uncomfortable"));
        } else if (!tempRelevant || t.temperature < warnT - 0.7) {
            resolve(tKey);
        }

        String cKey = "C:" + r.id;
        if (t.co2 >= 1000) {
            Severity sev = t.co2 >= 1500 ? Severity.CRITICAL : Severity.WARNING;
            raise(cKey, Kind.CO2, sev, r.id, null, "Poor air quality in " + r.name,
                    String.format("CO₂ at %d ppm — increase ventilation", (int) t.co2));
        } else if (t.co2 < 950) {
            resolve(cKey);
        }

        String oKey = "O:" + r.id;
        if (t.people() > r.capacity) {
            raise(oKey, Kind.OVER_CAPACITY, Severity.WARNING, r.id, null, r.name + " over capacity",
                    t.people() + " people in a room rated for " + r.capacity);
        } else {
            resolve(oKey);
        }

        List<Device> running = ds.stream().filter(d -> d.isOn() && !d.isEssential()).toList();
        String wKey = "W:" + r.id;
        if (!occupied && !running.isEmpty() && t.emptyMinutes >= 30) {
            double w = running.stream().mapToDouble(d -> deviceWatts.getOrDefault(d.id, 0.0)).sum();
            raise(wKey, Kind.ENERGY_WASTE, Severity.INFO, r.id, null, "Energy waste in " + r.name,
                    String.format("%d device%s left on in an empty room (%.1f kW)", running.size(),
                            running.size() > 1 ? "s" : "", w / 1000));
        } else {
            resolve(wKey);
        }

        for (Device d : ds) {
            String fKey = "F:" + d.id;
            if (d.status == DeviceStatus.FAULT) {
                boolean critical = server || d.type == DeviceType.SERVER_RACK || d.type == DeviceType.UPS;
                raise(fKey, Kind.DEVICE_FAULT, critical ? Severity.CRITICAL : Severity.WARNING, r.id, d.id,
                        d.name + " fault", d.name + " in " + r.name + " has stopped responding — dispatch maintenance");
            } else {
                resolve(fKey);
            }
        }
    }

    private void raise(String key, Kind kind, Severity sev, Long roomId, Long deviceId, String title, String message) {
        Alert a = activeAlerts.get(key);
        if (a == null) {
            a = new Alert(nextAlertId++, key, kind, sev, roomId, deviceId, title, message, stamp());
            alerts.add(a);
            activeAlerts.put(key, a);
            if (alerts.size() > 300) alerts.remove(0);
            if (sev != Severity.INFO || kind == Kind.ENERGY_WASTE) log(sev == Severity.CRITICAL ? "alert" : "warn", title + ": " + message);
        } else {
            if (sev.ordinal() > a.severity.ordinal()) {
                a.acknowledged = false;
                log("alert", "Escalated: " + title);
            }
            a.severity = sev.ordinal() > a.severity.ordinal() ? sev : a.severity;
            a.title = title;
            a.message = message;
        }
    }

    private void resolve(String key) {
        Alert a = activeAlerts.remove(key);
        if (a != null) {
            a.active = false;
            a.resolvedAt = stamp();
            log("ok", "Resolved: " + a.title);
        }
    }

    // ------------------------------------------------------------------ operator actions

    private void setStatus(Device d, DeviceStatus status) {
        if (d.status == status) return;
        if (status != DeviceStatus.FAULT && telemetry.containsKey(d.room.id)) {
            telemetry.get(d.room.id).lastDeviceChange = epochMin(simTime);
        }
        d.status = status;
        deviceRepo.save(d);
    }

    public synchronized Device setPower(long deviceId, boolean on) {
        Device d = device(deviceId);
        if (d.status == DeviceStatus.FAULT) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, d.name + " is faulty — repair it first");
        }
        DeviceStatus target = on ? DeviceStatus.ON : DeviceStatus.OFF;
        if (d.status != target) {
            setStatus(d, target);
            log("action", actor() + " switched " + (on ? "ON " : "OFF ") + d.name + " in " + rooms.get(d.room.id).name);
        }
        return d;
    }

    public synchronized Device repair(long deviceId) {
        Device d = device(deviceId);
        if (d.status == DeviceStatus.FAULT) {
            setStatus(d, d.isEssential() ? DeviceStatus.ON : DeviceStatus.OFF);
            resolve("F:" + d.id);
            log("action", actor() + " had " + d.name + " in " + rooms.get(d.room.id).name + " repaired");
        }
        return d;
    }

    public synchronized Device injectFault(long deviceId) {
        Device d = device(deviceId);
        if (d.status != DeviceStatus.FAULT) {
            setStatus(d, DeviceStatus.FAULT);
            log("alert", actor() + " injected a simulated fault: " + d.name + " in " + rooms.get(d.room.id).name);
            evaluateRoomAlerts(rooms.get(d.room.id), telemetry.get(d.room.id), devicesByRoom.get(d.room.id),
                    telemetry.get(d.room.id).people() > 0);
        }
        return d;
    }

    public synchronized void setSetpoint(long roomId, double value) {
        Room r = room(roomId);
        r.setpoint = Math.max(16, Math.min(30, Math.round(value * 2) / 2.0));
        roomRepo.save(r);
        log("action", String.format("%s set the AC setpoint in %s to %.1f °C", actor(), r.name, r.setpoint));
    }

    public synchronized void setOccupancyOverride(long roomId, Double value) {
        Room r = room(roomId);
        RoomTelemetry t = telemetry.get(roomId);
        if (value == null) {
            t.occupancyOverride = null;
            log("action", actor() + " returned occupancy in " + r.name + " to the timetable");
        } else {
            t.occupancyOverride = (int) Math.max(0, Math.min(r.capacity * 1.5, Math.round(value)));
            log("action", "Scenario by " + actor() + ": " + t.occupancyOverride + " people sent to " + r.name);
        }
    }

    public synchronized int roomAllOff(long roomId) {
        Room r = room(roomId);
        int n = 0;
        for (Device d : devicesByRoom.get(roomId)) {
            if (d.isOn() && !d.isEssential()) {
                setStatus(d, DeviceStatus.OFF);
                n++;
            }
        }
        log("action", actor() + " switched off " + n + " device" + (n == 1 ? "" : "s") + " in " + r.name);
        return n;
    }

    public synchronized void acknowledge(long alertId) {
        alerts.stream().filter(a -> a.id == alertId).findFirst()
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "No alert " + alertId))
                .acknowledged = true;
    }

    public synchronized void updateSettings(Dtos.SettingsRequest req) {
        if (req.speed() != null && Arrays.stream(SPEEDS).anyMatch(s -> s == req.speed())) speed = req.speed();
        if (req.paused() != null) paused = req.paused();
        if (req.smartMode() != null && req.smartMode() != smartMode) {
            smartMode = req.smartMode();
            log("action", actor() + (smartMode ? " enabled" : " disabled") + " smart energy mode");
        }
        if (req.heatwave() != null && req.heatwave() != heatwave) {
            heatwave = req.heatwave();
            log(heatwave ? "warn" : "action", heatwave ? "Scenario by " + actor() + ": heatwave (+7 °C outdoors)" : actor() + " ended the heatwave scenario");
        }
        if (req.evacuation() != null && req.evacuation() != evacuation) {
            evacuation = req.evacuation();
            log(evacuation ? "warn" : "action", evacuation ? "Scenario by " + actor() + ": evacuation drill, building clearing" : actor() + " ended the evacuation drill");
        }
    }

    // ------------------------------------------------------------------ read models

    public synchronized Dtos.TwinModel model() {
        Dtos.BuildingDto b = new Dtos.BuildingDto(building.id, building.name, building.campus, building.description);
        List<Dtos.FloorDto> fs = new ArrayList<>();
        for (Floor f : floors) {
            List<Dtos.RoomDto> rs = new ArrayList<>();
            for (Room r : rooms.values()) {
                if (!r.floor.id.equals(f.id)) continue;
                List<Dtos.DeviceDto> dd = devicesByRoom.get(r.id).stream()
                        .map(d -> new Dtos.DeviceDto(d.id, d.name, d.type.name(), d.type.label, d.ratedWatts, d.isEssential()))
                        .toList();
                rs.add(new Dtos.RoomDto(r.id, r.code, r.name, r.type.name(), r.type.label, r.capacity,
                        r.posX, r.posY, r.width, r.height, r.setpoint, dd));
            }
            fs.add(new Dtos.FloorDto(f.id, f.levelNo, f.name, rs));
        }
        return new Dtos.TwinModel(modelVersion, b, fs);
    }

    public synchronized Dtos.Snapshot snapshot() {
        List<Dtos.RoomLive> rl = new ArrayList<>();
        for (Room r : rooms.values()) {
            RoomTelemetry t = telemetry.get(r.id);
            rl.add(new Dtos.RoomLive(r.id, round1(t.temperature), round1(t.humidity), (int) t.co2, t.people(),
                    Math.round(t.power), (int) t.lux, r.setpoint, t.occupancyOverride, health(r.id),
                    round1(t.energyKwh)));
        }
        List<Dtos.DeviceLive> dl = devices.values().stream()
                .map(d -> new Dtos.DeviceLive(d.id, d.status.name(), Math.round(deviceWatts.getOrDefault(d.id, 0.0))))
                .toList();
        List<Dtos.AlertDto> al = new ArrayList<>();
        for (int i = alerts.size() - 1; i >= 0 && al.size() < 40; i--) {
            Alert a = alerts.get(i);
            if (a.active || al.size() < 25) al.add(a.toDto());
        }
        return new Dtos.Snapshot(tick, modelVersion, simTime.format(HHMM), simTime.format(DATE), round1(outdoorTemp),
                new Dtos.Settings(speed, paused, smartMode, heatwave, evacuation), summary(), rl, dl, al,
                new ArrayList<>(log));
    }

    public synchronized List<Dtos.RoomPoint> roomHistory(long roomId) {
        room(roomId);
        return new ArrayList<>(telemetry.get(roomId).history);
    }

    public synchronized List<Dtos.BuildingPoint> buildingHistory() {
        return new ArrayList<>(buildingHistory);
    }

    public synchronized List<Dtos.AlertDto> allAlerts() {
        List<Dtos.AlertDto> out = new ArrayList<>();
        for (int i = alerts.size() - 1; i >= 0; i--) out.add(alerts.get(i).toDto());
        return out;
    }

    private Dtos.Summary summary() {
        double power = 0, tempSum = 0, co2Sum = 0;
        int occ = 0, cap = 0, n = 0, on = 0, fault = 0;
        for (Room r : rooms.values()) {
            RoomTelemetry t = telemetry.get(r.id);
            power += t.power;
            occ += t.people();
            cap += r.capacity;
            if (r.type != RoomType.UTILITY) {
                tempSum += t.temperature;
                co2Sum += t.co2;
                n++;
            }
        }
        for (Device d : devices.values()) {
            if (d.status == DeviceStatus.ON) on++;
            if (d.status == DeviceStatus.FAULT) fault++;
        }
        return new Dtos.Summary(round1(power / 1000), round1(energyKwh), round1(tempSum / Math.max(1, n)), occ, cap,
                (int) (co2Sum / Math.max(1, n)), on, fault, devices.size(), activeAlerts.size());
    }

    private String health(long roomId) {
        Severity worst = null;
        for (Alert a : activeAlerts.values()) {
            if (Objects.equals(a.roomId, roomId) && (worst == null || a.severity.ordinal() > worst.ordinal())) worst = a.severity;
        }
        return worst == null ? "OK" : worst.name();
    }

    // ------------------------------------------------------------------ predictions

    public record Now(LocalDateTime time, double powerKw, double energyKwh) {}

    public synchronized Now now() {
        Dtos.Summary s = summary();
        return new Now(simTime, s.powerKw(), energyKwh);
    }

    /**
     * Short-term forecast for one room over the next hour (5-minute steps). Temperature, CO2 and power use
     * damped Holt (double exponential) smoothing over the last two hours of readings; occupancy follows the
     * room's timetable, since that is known ahead of time.
     */
    public synchronized Dtos.RoomForecast forecast(long roomId) {
        Room r = room(roomId);
        RoomTelemetry t = telemetry.get(roomId);
        List<Dtos.RoomPoint> h = new ArrayList<>(t.history);
        long now = epochMin(simTime);
        int n = 24, step = 5, horizon = 12;
        double[] temp = resample(h, now, n, step, Dtos.RoomPoint::temperature);
        double[] co2 = resample(h, now, n, step, p -> p.co2());
        double[] pow = resample(h, now, n, step, Dtos.RoomPoint::power);
        double[] fT = Forecasting.holt(temp, horizon, 0.5, 0.3, 0.85);
        double[] fC = Forecasting.holt(co2, horizon, 0.5, 0.3, 0.85);
        double[] fP = Forecasting.holt(pow, horizon, 0.6, 0.2, 0.8);

        List<Dtos.ForecastPoint> pts = new ArrayList<>();
        int[] occ = new int[horizon];
        for (int k = 0; k < horizon; k++) {
            LocalDateTime ft = simTime.plusMinutes((long) (k + 1) * step);
            occ[k] = evacuation ? 0 : t.occupancyOverride != null ? t.occupancyOverride
                    : (int) Math.round(targetOccupancy(r, ft) * r.capacity);
            pts.add(new Dtos.ForecastPoint(ft.format(HHMM), round1(Math.max(10, Math.min(50, fT[k]))),
                    (int) Math.max(400, fC[k]), occ[k], Math.max(0, Math.round(fP[k]))));
        }

        List<String> insights = new ArrayList<>();
        boolean server = r.type == RoomType.SERVER_ROOM;
        double warnT = server ? 26 : 29;
        Dtos.ForecastPoint endPt = pts.get(pts.size() - 1);
        if (t.temperature >= warnT && (t.people() > 0 || server)) {
            insights.add(String.format("Already %.1f °C, above the %.0f °C limit. Forecast for %s is %.1f °C%s.",
                    t.temperature, warnT, endPt.time(), endPt.temperature(),
                    devicesByRoom.get(roomId).stream().anyMatch(d -> d.type == DeviceType.AC && d.status == DeviceStatus.FAULT)
                            ? ". An AC is faulty, so repair it first" : ""));
        }
        if (t.co2 >= 1000 && t.people() > 0) {
            insights.add(String.format("CO₂ is already %d ppm. Forecast for %s is %d ppm. Improve ventilation.", (int) t.co2, endPt.time(), endPt.co2()));
        }
        for (Dtos.ForecastPoint p : pts) {
            if (p.temperature() >= warnT && t.temperature < warnT && (p.occupancy() > 0 || server)) {
                insights.add(String.format("Temperature is projected to reach %.1f °C by %s. Pre-cool now or lower the setpoint.",
                        p.temperature(), p.time()));
                break;
            }
        }
        for (Dtos.ForecastPoint p : pts) {
            if (p.co2() >= 1000 && t.co2 < 1000) {
                insights.add("CO₂ is projected to pass 1000 ppm around " + p.time() + ". Open windows or switch on the fans.");
                break;
            }
        }
        int nowOcc = t.people();
        for (int k = 0; k < horizon; k++) {
            if (nowOcc > 0 && occ[k] == 0) {
                long running = devicesByRoom.get(roomId).stream().filter(d -> d.isOn() && !d.isEssential()).count();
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
        return new Dtos.RoomForecast(roomId, "Damped Holt smoothing (temperature, CO₂, power) + timetable (occupancy)", pts, insights);
    }

    private static double[] resample(List<Dtos.RoomPoint> h, long now, int n, int step,
                                     java.util.function.ToDoubleFunction<Dtos.RoomPoint> f) {
        double[] out = new double[n];
        int j = 0;
        for (int i = 0; i < n; i++) {
            long g = now - (long) (n - 1 - i) * step;
            while (j + 1 < h.size() && h.get(j + 1).ts() <= g) j++;
            out[i] = h.isEmpty() ? 0 : f.applyAsDouble(h.get(j));
        }
        return out;
    }

    /** Read-only view used by the assistant. */
    public synchronized Map<Long, List<Device>> devicesByRoomView() {
        Map<Long, List<Device>> m = new HashMap<>();
        devicesByRoom.forEach((k, v) -> m.put(k, List.copyOf(v)));
        return m;
    }

    // ------------------------------------------------------------------ helpers

    private static long epochMin(LocalDateTime t) {
        return t.toEpochSecond(java.time.ZoneOffset.UTC) / 60;
    }

    private Device device(long id) {
        Device d = devices.get(id);
        if (d == null) throw new ResponseStatusException(HttpStatus.NOT_FOUND, "No device " + id);
        return d;
    }

    private Room room(long id) {
        Room r = rooms.get(id);
        if (r == null) throw new ResponseStatusException(HttpStatus.NOT_FOUND, "No room " + id);
        return r;
    }

    /** Who is making the current request, for the activity log. */
    private static String actor() {
        var a = org.springframework.security.core.context.SecurityContextHolder.getContext().getAuthentication();
        return a == null || a instanceof org.springframework.security.authentication.AnonymousAuthenticationToken
                ? "System" : a.getName();
    }

    private void log(String level, String text) {
        log.addFirst(new Dtos.LogEntry(stamp(), level, text));
        if (log.size() > 60) log.removeLast();
    }

    private String stamp() {
        return simTime.format(HHMM);
    }

    private static double bell(double x, double mu, double sigma) {
        double z = (x - mu) / sigma;
        return Math.exp(-0.5 * z * z);
    }

    /** Deterministic 0..1 hash so the timetable is stable for a given room/day/hour. */
    private static double hash(long seed) {
        long x = seed * 0x9E3779B97F4A7C15L;
        x ^= (x >>> 31);
        x *= 0xBF58476D1CE4E5B9L;
        x ^= (x >>> 29);
        return (x >>> 11) / (double) (1L << 53);
    }

    private static double round1(double v) {
        return Math.round(v * 10) / 10.0;
    }
}
