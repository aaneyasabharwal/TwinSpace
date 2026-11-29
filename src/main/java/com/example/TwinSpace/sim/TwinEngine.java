package com.example.TwinSpace.sim;

import static com.example.TwinSpace.sim.model.SimMath.round1;

import com.example.TwinSpace.config.BuildingConfig;
import com.example.TwinSpace.config.SimProperties;
import com.example.TwinSpace.domain.*;
import com.example.TwinSpace.scenario.Scenario;
import com.example.TwinSpace.scenario.ScenarioContext;
import com.example.TwinSpace.sim.Alert.Kind;
import com.example.TwinSpace.sim.Alert.Severity;
import com.example.TwinSpace.sim.model.AnomalyDetector;
import com.example.TwinSpace.sim.model.EnvironmentModel;
import com.example.TwinSpace.sim.model.OccupancyModel;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.*;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.function.Supplier;
import java.util.random.RandomGenerator;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.http.HttpStatus;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

/**
 * The digital twin's simulation core. It holds the in-memory model of the building, advances a simulated
 * clock and, on every step, updates each room's SIMULATED occupancy, temperature, humidity, CO2, light and
 * power; it mimics occupant behaviour, runs scenarios, and raises / resolves alerts.
 *
 * The maths lives in {@link EnvironmentModel}, {@link OccupancyModel} and {@link AnomalyDetector}; alert
 * bookkeeping in {@link AlertBook}; room forecasts in {@link RoomForecaster}. This class orchestrates them.
 *
 * All mutable state is guarded by {@code this}; snapshots are built under the lock and published after it.
 */
@Service
public class TwinEngine {

    private static final DateTimeFormatter HHMM = DateTimeFormatter.ofPattern("HH:mm");
    private static final DateTimeFormatter DATE = DateTimeFormatter.ofPattern("EEE d MMM");
    private static final DateTimeFormatter STAMP = DateTimeFormatter.ofPattern("EEE d MMM HH:mm");
    private static final int LIVE_HISTORY = 240;
    private static final int[] SPEEDS = {1, 2, 5, 10};
    private static final int SAMPLE_MINUTES = 15;
    public static final int MAX_ADVANCE_MINUTES = 240;
    static final List<String> SENSORS = List.of("Temperature", "Humidity", "CO₂", "Occupancy", "Light", "Power");

    private final BuildingRepository buildingRepo;
    private final FloorRepository floorRepo;
    private final RoomRepository roomRepo;
    private final DeviceRepository deviceRepo;
    private final SensorReadingRepository readingRepo;
    private final ScenarioRunRepository runRepo;
    private final HistoryWriter historyWriter;
    private final StreamHub hub;
    private final SimProperties props;
    private final BuildingConfig config;
    private final OccupancyModel occupancyModel;
    private final Map<String, Scenario> scenarios = new LinkedHashMap<>();

    // ---- model of the building ----
    private Building building;
    private List<Floor> floors = List.of();
    private final Map<Long, Room> rooms = new LinkedHashMap<>();
    private final Map<Long, Device> devices = new LinkedHashMap<>();
    private final Map<Long, List<Device>> devicesByRoom = new HashMap<>();
    private final Map<Long, RoomTelemetry> telemetry = new HashMap<>();
    private final Map<Long, Double> deviceWatts = new HashMap<>();

    // ---- simulation state ----
    private final Deque<Dtos.LogEntry> log = new ArrayDeque<>();
    private final AlertBook alerts = new AlertBook(this::log);
    private final Deque<Dtos.BuildingPoint> buildingHistory = new ArrayDeque<>();
    private final ScenarioCtx ctx = new ScenarioCtx();
    private RandomGenerator rnd;
    private LocalDateTime simTime;
    private long tick;
    private double outdoorOffset;
    private double outdoorTemp;
    private double energyKwh;
    private int speed;
    private boolean paused;
    private boolean smartMode;
    private boolean evacuation;
    /** True while generating the synthetic history: device changes are saved once at the end, readings in bulk. */
    private boolean backfilling;
    private final List<SensorReading> pendingReadings = new ArrayList<>();
    /** When each currently faulty device failed (simulated time), for the history generator's maintenance crew. */
    private final Map<Long, LocalDateTime> faultSince = new HashMap<>();
    /** In generated history, maintenance repairs a random fault this many simulated minutes after it happens. */
    private static final int HISTORY_REPAIR_MINUTES = 180;
    private ActiveScenario active;
    /** Bumped whenever an admin changes the building structure, so clients know to reload the model. */
    private long modelVersion = 1;
    private volatile boolean ready;
    private final CountDownLatch readyLatch = new CountDownLatch(1);

    private record ActiveScenario(Scenario scenario, ScenarioRun run, LocalDateTime startedAt,
                                  LocalDateTime endsAt, String startedBy) {}

    public TwinEngine(BuildingRepository buildingRepo, FloorRepository floorRepo, RoomRepository roomRepo,
                      DeviceRepository deviceRepo, SensorReadingRepository readingRepo, ScenarioRunRepository runRepo,
                      HistoryWriter historyWriter, StreamHub hub, SimProperties props, BuildingConfig config,
                      List<Scenario> scenarioBeans) {
        this.buildingRepo = buildingRepo;
        this.floorRepo = floorRepo;
        this.roomRepo = roomRepo;
        this.deviceRepo = deviceRepo;
        this.readingRepo = readingRepo;
        this.runRepo = runRepo;
        this.historyWriter = historyWriter;
        this.hub = hub;
        this.props = props;
        this.config = config;
        this.occupancyModel = new OccupancyModel(config.timetable());
        scenarioBeans.stream().sorted(Comparator.comparingInt(Scenario::order)).forEach(s -> scenarios.put(s.id(), s));
        this.speed = Arrays.stream(SPEEDS).anyMatch(s -> s == props.speed()) ? props.speed() : 2;
        this.paused = props.paused();
    }

    // ------------------------------------------------------------------ lifecycle

    /**
     * Loads the building and prepares the simulated clock. On an empty database it generates
     * {@code history-days} of synthetic history (seeded, so it is the same every time); on a database that
     * already holds readings it resumes 15 minutes after the last stored one, so restarting never duplicates
     * history.
     */
    @EventListener(ApplicationReadyEvent.class)
    public synchronized void load() {
        readStructure();
        // One seeded generator drives every random choice, so a fresh database always gets the same history.
        rnd = new SplittableRandom(props.seed());
        LocalDate liveDay = props.liveDay();
        LocalDateTime liveStart = liveDay.atTime(7, 30);
        Optional<SensorReading> latest = readingRepo.findTopByOrderBySimTimeDesc();

        backfilling = true;
        if (latest.isPresent()) {
            simTime = latest.get().simTime.plusMinutes(SAMPLE_MINUTES);
            // A scenario running when the app stopped cannot be resumed (its undo state was in memory):
            // close its run so it is not shown as running forever.
            List<ScenarioRun> open = runRepo.findByEndedAtIsNull();
            open.forEach(r -> r.endedAt = latest.get().simTime);
            runRepo.saveAll(open);
            outdoorTemp = EnvironmentModel.outdoorTemperature(simTime, 0);
            for (Room r : rooms.values()) {
                RoomTelemetry t = newTelemetry(r);
                readingRepo.findTopByRoomIdOrderBySimTimeDesc(r.id).ifPresent(x -> {
                    t.temperature = x.temperature;
                    t.humidity = x.humidity;
                    t.co2 = x.co2;
                    t.occupancy = x.occupancy;
                });
            }
        } else {
            simTime = liveDay.minusDays(props.historyDays()).atStartOfDay();
            outdoorTemp = EnvironmentModel.outdoorTemperature(simTime, 0);
            for (Room r : rooms.values()) newTelemetry(r);
            generateHistory(liveDay, liveStart);
        }
        // A short warm-up so live charts have points and the rooms have settled.
        for (int i = 0; i < 45; i++) step(2);
        flushReadings();
        backfilling = false;
        deviceRepo.saveAll(devices.values());

        // Start the live session with a clean log and only the alerts that are still open.
        log.clear();
        alerts.forgetResolved();
        log("info", String.format("Digital twin online (SIMULATED data, seed %d): %d rooms, %d devices, %d stored readings",
                props.seed(), rooms.size(), devices.size(), readingRepo.count()));
        if (latest.isPresent()) {
            long faulty = devices.values().stream().filter(d -> d.status == DeviceStatus.FAULT).count();
            if (faulty > 0) log("warn", faulty + " device" + (faulty > 1 ? "s were" : " was")
                    + " still faulty when TwinSpace last stopped. Repair them, or start \"Normal academic day\"");
        }
        ready = true;
        readyLatch.countDown();
    }

    /**
     * Runs the simulation from {@code historyDays} ago up to the live start, persisting a reading for every
     * room every 15 simulated minutes, and replays the configured history incidents (controlled anomalies)
     * through the normal scenario mechanism.
     */
    private void generateHistory(LocalDate liveDay, LocalDateTime liveStart) {
        Deque<Map.Entry<LocalDateTime, BuildingConfig.HistoryIncident>> incidents = new ArrayDeque<>();
        Optional.ofNullable(config.historyIncidents()).orElse(List.of()).stream()
                .filter(i -> i.daysAgo() > 0 && i.daysAgo() <= props.historyDays() && scenarios.containsKey(i.scenario()))
                .map(i -> Map.entry(liveDay.minusDays(i.daysAgo()).atTime(java.time.LocalTime.parse(i.at())), i))
                .sorted(Map.Entry.comparingByKey())
                .forEach(incidents::add);
        LocalDateTime stopAt = liveStart.minusMinutes(90);
        while (simTime.isBefore(stopAt)) {
            while (!incidents.isEmpty() && !incidents.peekFirst().getKey().isAfter(simTime)) {
                var inc = incidents.pollFirst().getValue();
                activate(inc.scenario(), inc.minutes(), ScenarioRun.Source.HISTORY, "History generator");
            }
            step(5);
            if (pendingReadings.size() >= 5000) flushReadings();
        }
        stopActive("history complete");
        // The generated days had no operator: assume maintenance fixed any faults before today starts.
        ctx.repairAll();
    }

    private RoomTelemetry newTelemetry(Room r) {
        double start = r.type == RoomType.SERVER_ROOM ? r.setpoint + 0.5 : outdoorTemp - 2 + rnd.nextDouble();
        RoomTelemetry t = new RoomTelemetry(start);
        telemetry.put(r.id, t);
        return t;
    }

    /** (Re)reads the building, floors, rooms and devices from the database into the in-memory model. */
    private void readStructure() {
        building = buildingRepo.findAll().stream().findFirst()
                .orElseThrow(() -> new IllegalStateException("No building in the database"));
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
     * Runs an admin change to the building's structure while the simulation is held, then reloads the model:
     * new rooms start sensing, removed ones stop and their alerts close. A running scenario is ended first
     * because it may refer to rooms or devices being changed.
     */
    public synchronized <T> T changeStructure(Supplier<T> change) {
        stopActive("building changed by an admin");
        T result = change.get();
        readStructure();
        telemetry.keySet().retainAll(rooms.keySet());
        deviceWatts.keySet().retainAll(devices.keySet());
        for (Room r : rooms.values()) if (!telemetry.containsKey(r.id)) newTelemetry(r);
        alerts.resolveIf(a -> (a.roomId != null && !rooms.containsKey(a.roomId))
                || (a.deviceId != null && !devices.containsKey(a.deviceId)), stamp());
        modelVersion++;
        return result;
    }

    /** Records an admin action in the activity log. */
    public synchronized void adminLog(String text) {
        log("admin", actor() + " " + text);
    }

    /** Blocks API callers until the twin has finished loading (requests can arrive before start-up completes). */
    public void awaitReady() {
        try {
            if (!readyLatch.await(120, TimeUnit.SECONDS)) {
                throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "Digital twin is still starting");
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "Interrupted");
        }
    }

    public boolean isReady() {
        return ready;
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

    /** Fast-forwards the simulation by up to {@link #MAX_ADVANCE_MINUTES} simulated minutes. */
    public Dtos.Snapshot advance(int minutes) {
        if (minutes < 1 || minutes > MAX_ADVANCE_MINUTES) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Advance between 1 and " + MAX_ADVANCE_MINUTES + " minutes");
        }
        Dtos.Snapshot snap;
        synchronized (this) {
            log("action", actor() + " fast-forwarded the simulation by " + minutes + " min");
            int left = minutes;
            while (left > 0) {
                int m = Math.min(5, left);
                step(m);
                left -= m;
            }
            snap = snapshot();
        }
        hub.publish(snap);
        return snap;
    }

    // ------------------------------------------------------------------ simulation step

    private void step(int minutes) {
        double dt = minutes;
        LocalDateTime prev = simTime;
        simTime = simTime.plusMinutes(minutes);
        if (!simTime.toLocalDate().equals(prev.toLocalDate())) {
            energyKwh = 0;
            telemetry.values().forEach(t -> t.energyKwh = 0);
            log("info", "New simulated day: " + simTime.format(DATE));
        }
        tick++;
        // Security does a night round at 21:00 and switches off whatever was left on in empty rooms.
        LocalDateTime round = simTime.toLocalDate().atTime(21, 0);
        if (!prev.isAfter(round) && simTime.isAfter(round)) nightRound();
        if (active != null && active.endsAt() != null && !simTime.isBefore(active.endsAt())) stopActive("finished");

        outdoorTemp = EnvironmentModel.outdoorTemperature(simTime, outdoorOffset);
        double daylight = EnvironmentModel.daylight(simTime);
        double hour = simTime.getHour() + simTime.getMinute() / 60.0;
        long nowMin = epochMin(simTime);

        double totalW = 0;
        for (Room r : rooms.values()) {
            RoomTelemetry t = telemetry.get(r.id);
            List<Device> ds = devicesByRoom.get(r.id);

            // Occupancy: people drift toward the timetable (or scenario) target.
            double target = evacuation ? 0 : t.occupancyOverride != null ? t.occupancyOverride
                    : occupancyModel.targetFraction(r.type, r.id, simTime) * r.capacity;
            double before = t.occupancy;
            double alpha = Math.min(1, (evacuation ? 0.6 : 0.25) * dt);
            t.occupancy = Math.max(0, t.occupancy + (target - t.occupancy) * alpha
                    + (target > 0 ? rnd.nextGaussian() * 0.04 * r.capacity * Math.min(1, dt / 4) : 0));
            if (target == 0 && t.occupancy < 0.5) t.occupancy = 0;
            // Only a scenario override can push a room past its rated capacity.
            if (t.occupancyOverride == null) t.occupancy = Math.min(t.occupancy, r.capacity);
            boolean occupied = t.people() > 0;
            boolean justLeft = before >= 0.5 && !occupied;
            t.emptyMinutes = occupied ? 0 : t.emptyMinutes + dt;

            occupantBehaviour(r, t, ds, occupied, justLeft);
            if (smartMode && !occupied && t.emptyMinutes >= 15) smartShutdown(r, ds);
            if (props.randomFaults()) randomFaults(r, ds, dt);
            if (backfilling && active == null) historyMaintenance(ds);

            // Physics.
            double area = area(r);
            double heatKw = t.occupancy * 0.1;
            int acRunning = 0;
            boolean fansOn = false, lightsOn = false;
            for (Device d : ds) {
                if (!d.isOn()) continue;
                switch (d.type) {
                    case AC -> acRunning++;
                    case FAN -> fansOn = true;
                    case LIGHTING -> lightsOn = true;
                    default -> { }
                }
                if (d.type != DeviceType.AC) heatKw += d.ratedWatts / 1000.0 * EnvironmentModel.heatFraction(d.type);
            }
            double ventilation = t.ventilation * r.type.ventilationFactor;
            EnvironmentModel.Thermal th = EnvironmentModel.temperature(t.temperature, outdoorTemp, heatKw, area,
                    acRunning, r.setpoint, ventilation, dt);
            t.temperature = th.temperature() + rnd.nextGaussian() * 0.03;
            double occRatio = t.occupancy / Math.max(1, r.capacity);
            t.humidity = EnvironmentModel.humidity(t.humidity,
                    EnvironmentModel.humidityTarget(acRunning > 0, occRatio, t.ventilation, outdoorOffset), dt, rnd.nextGaussian() * 0.2);
            t.co2 = EnvironmentModel.co2(t.co2, t.occupancy, area, EnvironmentModel.airExchange(fansOn, ventilation), dt,
                    rnd.nextGaussian() * 3);
            t.lux = EnvironmentModel.lux(daylight, r.type.daylightFactor, lightsOn);

            double roomW = 0;
            for (Device d : ds) {
                double w = d.isOn() ? EnvironmentModel.devicePower(d.type, d.ratedWatts, occRatio, th.acLoad(), hour,
                        rnd.nextDouble(), rnd.nextGaussian()) : 0;
                deviceWatts.put(d.id, w);
                roomW += w;
            }
            t.power = roomW;
            t.energyKwh += roomW / 1000.0 * dt / 60.0;
            totalW += roomW;

            t.history.addLast(new Dtos.RoomPoint(nowMin, simTime.format(HHMM), round1(t.temperature),
                    round1(t.humidity), (int) t.co2, t.people(), Math.round(roomW), (int) t.lux));
            if (t.history.size() > LIVE_HISTORY) t.history.removeFirst();

            t.anomalyQuietMinutes += dt;
            if (!backfilling || tick % 3 == 0) {
                AnomalyDetector.detect(List.copyOf(t.history), r.capacity, t.lastDeviceChange).ifPresent(text -> {
                    t.anomalyQuietMinutes = 0;
                    t.anomalyText = text;
                });
            }
            evaluateRoomAlerts(r, t, ds, occupied);
        }
        energyKwh += totalW / 1000.0 * dt / 60.0;

        // Persist a SIMULATED historical sample every 15 simulated minutes.
        if (epochMin(prev) / SAMPLE_MINUTES != nowMin / SAMPLE_MINUTES) {
            String scenarioId = active == null ? null : active.scenario().id();
            List<SensorReading> batch = new ArrayList<>(rooms.size());
            for (Room r : rooms.values()) {
                RoomTelemetry t = telemetry.get(r.id);
                int on = (int) devicesByRoom.get(r.id).stream().filter(Device::isOn).count();
                batch.add(new SensorReading(r.id, simTime, round1(t.temperature), round1(t.humidity), (int) t.co2,
                        t.people(), Math.round(t.power)).withExtras((int) t.lux, on, scenarioId));
            }
            if (backfilling) pendingReadings.addAll(batch); else historyWriter.write(batch);
        }

        Dtos.Summary s = summary();
        buildingHistory.addLast(new Dtos.BuildingPoint(simTime.format(HHMM), s.powerKw(), s.avgTemp(), s.occupancy(),
                round1(outdoorTemp)));
        if (buildingHistory.size() > LIVE_HISTORY) buildingHistory.removeFirst();
    }

    private void flushReadings() {
        historyWriter.write(pendingReadings);
        pendingReadings.clear();
    }

    /** Room size in the physics model's normalised units (1.0 ≈ an 80 m² room). */
    private static double area(Room r) {
        return Math.max(0.2, r.width * r.height / 50_000.0);
    }

    /** Share of rooms where the last person out switches everything off. */
    private static final double TIDY_LEAVER = 0.75;

    /**
     * People switch things on when they arrive. When a room empties, the last person usually switches everything
     * off; otherwise roughly half of the devices are left running (the source of energy-waste alerts).
     */
    private void occupantBehaviour(Room r, RoomTelemetry t, List<Device> ds, boolean occupied, boolean justLeft) {
        int people = t.people();
        double offChance = justLeft ? (rnd.nextDouble() < TIDY_LEAVER ? 1 : 0.5) : 0;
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
            } else if (justLeft && d.status == DeviceStatus.ON && rnd.nextDouble() < offChance) {
                setStatus(d, DeviceStatus.OFF);
            }
        }
    }

    /**
     * The generated history has no operator, so a simulated maintenance crew repairs each random fault three
     * hours after it happens. (In the live twin faults stay until an operator repairs them.)
     */
    private void historyMaintenance(List<Device> ds) {
        for (Device d : ds) {
            LocalDateTime since = faultSince.get(d.id);
            if (d.status == DeviceStatus.FAULT && since != null && !since.plusMinutes(HISTORY_REPAIR_MINUTES).isAfter(simTime)) {
                setStatus(d, d.isEssential() ? DeviceStatus.ON : DeviceStatus.OFF);
            }
        }
    }

    /** Rare random failures: two or three per simulated day across the building. */
    private void randomFaults(Room r, List<Device> ds, double dt) {
        for (Device d : ds) {
            if (d.status != DeviceStatus.FAULT && d.type != DeviceType.SENSOR
                    && rnd.nextDouble() < 0.00001 * dt * (d.status == DeviceStatus.ON ? 1.5 : 0.5)) {
                setStatus(d, DeviceStatus.FAULT);
                log("alert", "Fault detected: " + d.name + " in " + r.name);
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

    // ------------------------------------------------------------------ alert rules

    private void evaluateRoomAlerts(Room r, RoomTelemetry t, List<Device> ds, boolean occupied) {
        String at = stamp();
        String aKey = "A:" + r.id;
        if (t.anomalyQuietMinutes < 30 && t.anomalyText != null) {
            alerts.raise(aKey, Kind.ANOMALY, Severity.WARNING, r.id, null, "Anomaly detected in " + r.name, t.anomalyText, at);
        } else {
            alerts.resolve(aKey, at);
        }

        boolean server = r.type == RoomType.SERVER_ROOM;
        double warnT = server ? Alert.SERVER_TEMP_WARN : Alert.TEMP_WARN, critT = server ? Alert.SERVER_TEMP_CRIT : Alert.TEMP_CRIT;
        // Rooms without air conditioning (restrooms) cannot be cooled, so comfort alerts would be noise there.
        boolean tempRelevant = (occupied || server) && r.type != RoomType.UTILITY;
        String tKey = "T:" + r.id;
        if (tempRelevant && t.temperature >= warnT) {
            Severity sev = t.temperature >= critT ? Severity.CRITICAL : Severity.WARNING;
            alerts.raise(tKey, Kind.HIGH_TEMP, sev, r.id, null, "High temperature in " + r.name,
                    String.format("%.1f °C (threshold %.0f °C)%s", t.temperature, warnT,
                            server ? ", equipment at risk" : ", occupants uncomfortable"), at);
        } else if (!tempRelevant || t.temperature < warnT - Alert.TEMP_CLEAR_MARGIN) {
            alerts.resolve(tKey, at);
        }

        String cKey = "C:" + r.id;
        if (t.co2 >= Alert.CO2_WARN) {
            Severity sev = t.co2 >= Alert.CO2_CRIT ? Severity.CRITICAL : Severity.WARNING;
            alerts.raise(cKey, Kind.CO2, sev, r.id, null, "Poor air quality in " + r.name,
                    String.format("CO₂ at %d ppm%s", (int) t.co2,
                            t.ventilation < 1 ? ", ventilation reduced to " + Math.round(t.ventilation * 100) + "%" : ", increase ventilation"), at);
        } else if (t.co2 < Alert.CO2_CLEAR) {
            alerts.resolve(cKey, at);
        }

        String oKey = "O:" + r.id;
        if (t.people() > r.capacity) {
            alerts.raise(oKey, Kind.OVER_CAPACITY, Severity.WARNING, r.id, null, r.name + " over capacity",
                    t.people() + " people in a room rated for " + r.capacity, at);
        } else {
            alerts.resolve(oKey, at);
        }

        List<Device> running = ds.stream().filter(d -> d.isOn() && !d.isEssential()).toList();
        String wKey = "W:" + r.id;
        double wastedW = running.stream().mapToDouble(d -> deviceWatts.getOrDefault(d.id, 0.0)).sum();
        if (!occupied && wastedW >= Alert.WASTE_MIN_WATTS && t.emptyMinutes >= Alert.WASTE_EMPTY_MINUTES) {
            double w = wastedW;
            alerts.raise(wKey, Kind.ENERGY_WASTE, Severity.INFO, r.id, null, "Energy waste in " + r.name,
                    String.format("%d device%s left on in an empty room (%.1f kW)", running.size(),
                            running.size() > 1 ? "s" : "", w / 1000), at);
        } else {
            alerts.resolve(wKey, at);
        }

        for (Device d : ds) {
            String fKey = "F:" + d.id;
            if (d.status == DeviceStatus.FAULT) {
                boolean critical = server || d.type == DeviceType.SERVER_RACK || d.type == DeviceType.UPS;
                alerts.raise(fKey, Kind.DEVICE_FAULT, critical ? Severity.CRITICAL : Severity.WARNING, r.id, d.id,
                        d.name + " fault", d.name + " in " + r.name + " has stopped responding; dispatch maintenance", at);
            } else {
                alerts.resolve(fKey, at);
            }
        }
    }

    // ------------------------------------------------------------------ scenarios

    public synchronized List<Dtos.ScenarioDto> scenarios() {
        return scenarios.values().stream().map(s -> new Dtos.ScenarioDto(s.id(), s.title(), s.description(),
                s.expectedEffects(), s.category(), s.defaultDurationMinutes(), s.isBaseline())).toList();
    }

    /** Starts a scenario in the live twin (ending any other). Returns the new status, or null for the baseline. */
    public synchronized Dtos.ScenarioStatus startScenario(String id, Integer durationMinutes) {
        if (durationMinutes != null && (durationMinutes < 0 || durationMinutes > 1440)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Duration must be 0 to 1440 simulated minutes");
        }
        activate(id, durationMinutes, ScenarioRun.Source.LIVE, actor());
        return scenarioStatus();
    }

    public synchronized void stopScenario() {
        if (active == null) throw new ResponseStatusException(HttpStatus.CONFLICT, "No scenario is running");
        stopActive("stopped by " + actor());
    }

    public synchronized List<Dtos.Incident> recentScenarioRuns() {
        return runRepo.findTop20ByOrderByStartedAtDesc().stream().map(TwinEngine::incident).toList();
    }

    static Dtos.Incident incident(ScenarioRun r) {
        return new Dtos.Incident(r.scenarioId, r.title, r.source.name(), r.startedAt.format(STAMP),
                r.endedAt == null ? null : r.endedAt.format(STAMP));
    }

    private void activate(String id, Integer durationMinutes, ScenarioRun.Source source, String who) {
        Scenario s = scenarios.get(id);
        if (s == null) throw new ResponseStatusException(HttpStatus.NOT_FOUND, "No scenario " + id);
        stopActive("replaced by " + s.title());
        s.apply(ctx);
        if (s.isBaseline()) {
            log("action", (source == ScenarioRun.Source.LIVE ? who + " restored " : "Restored ") + "normal operation");
            return;
        }
        int minutes = durationMinutes != null ? durationMinutes : s.defaultDurationMinutes();
        LocalDateTime endsAt = minutes > 0 ? simTime.plusMinutes(minutes) : null;
        ScenarioRun run = runRepo.save(new ScenarioRun(s.id(), s.title(), source, simTime, who));
        active = new ActiveScenario(s, run, simTime, endsAt, who);
        if (source == ScenarioRun.Source.LIVE) {
            log("action", who + " started scenario \"" + s.title() + "\"" + (endsAt == null ? "" : " for " + minutes + " min"));
            // Show immediate consequences (e.g. device-fault alerts) without waiting for the next tick.
            for (Room r : rooms.values()) {
                RoomTelemetry t = telemetry.get(r.id);
                evaluateRoomAlerts(r, t, devicesByRoom.get(r.id), t.people() > 0);
            }
        }
    }

    private void stopActive(String why) {
        if (active == null) return;
        ActiveScenario a = active;
        active = null;
        a.scenario().revert(ctx);
        a.run().endedAt = simTime;
        runRepo.save(a.run());
        log("ok", "Scenario \"" + a.scenario().title() + "\" ended (" + why + ")");
    }

    private Dtos.ScenarioStatus scenarioStatus() {
        if (active == null) return null;
        Integer remaining = active.endsAt() == null ? null
                : (int) Math.max(0, java.time.Duration.between(simTime, active.endsAt()).toMinutes());
        return new Dtos.ScenarioStatus(active.scenario().id(), active.scenario().title(), active.scenario().category(),
                active.startedAt().format(HHMM), active.endsAt() == null ? null : active.endsAt().format(HHMM),
                remaining, active.startedBy());
    }

    /** The scenario's view of the engine: a fixed, narrow set of operations (see {@link ScenarioContext}). */
    private final class ScenarioCtx implements ScenarioContext {
        @Override public List<Room> rooms() { return List.copyOf(rooms.values()); }
        @Override public List<Device> devices(Room room) { return List.copyOf(devicesByRoom.getOrDefault(room.id, List.of())); }
        @Override public double outdoorOffset() { return outdoorOffset; }
        @Override public void setOutdoorOffset(double celsius) { outdoorOffset = celsius; }
        @Override public void setEvacuation(boolean on) { evacuation = on; }
        @Override public boolean smartMode() { return smartMode; }
        @Override public void setSmartMode(boolean on) { smartMode = on; }

        @Override
        public void setOccupancyOverride(Room room, Integer people) {
            RoomTelemetry t = telemetry.get(room.id);
            if (t == null) return;
            t.occupancyOverride = people == null ? null : Math.max(0, people);
            // A scenario that empties a room means "nobody is there now". Emptying it at once (rather than
            // letting people drift out) also stops the last-person-out behaviour from switching off devices
            // the scenario has just switched on.
            if (people != null && people == 0) t.occupancy = 0;
        }

        @Override
        public void setVentilation(Room room, double factor) {
            RoomTelemetry t = telemetry.get(room.id);
            if (t != null) t.ventilation = Math.max(0.05, Math.min(1.5, factor));
        }

        @Override
        public void setDeviceStatus(Device d, DeviceStatus status) {
            setStatus(d, status);
            if (status != DeviceStatus.FAULT) alerts.resolve("F:" + d.id, stamp());
        }

        @Override
        public void setSetpoint(Room room, double celsius) {
            room.setpoint = Math.max(16, Math.min(30, celsius));
            if (!backfilling) roomRepo.save(room);
        }

        @Override
        public void resetToBaseline() {
            outdoorOffset = 0;
            evacuation = false;
            for (RoomTelemetry t : telemetry.values()) {
                t.occupancyOverride = null;
                t.ventilation = 1;
            }
            repairAll();
        }

        void repairAll() {
            for (Device d : devices.values()) {
                if (d.status == DeviceStatus.FAULT) setDeviceStatus(d, d.isEssential() ? DeviceStatus.ON : DeviceStatus.OFF);
            }
        }

        @Override
        public void log(String level, String text) {
            TwinEngine.this.log(level, text);
        }
    }

    // ------------------------------------------------------------------ operator actions

    private void setStatus(Device d, DeviceStatus status) {
        if (d.status == status) return;
        if (status != DeviceStatus.FAULT && telemetry.containsKey(d.room.id)) {
            telemetry.get(d.room.id).lastDeviceChange = epochMin(simTime);
        }
        d.status = status;
        if (status == DeviceStatus.FAULT) faultSince.put(d.id, simTime); else faultSince.remove(d.id);
        if (!backfilling) deviceRepo.save(d);
    }

    public synchronized Device setPower(long deviceId, boolean on) {
        Device d = device(deviceId);
        if (d.status == DeviceStatus.FAULT) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, d.name + " is faulty; repair it first");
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
            alerts.resolve("F:" + d.id, stamp());
            log("action", actor() + " had " + d.name + " in " + rooms.get(d.room.id).name + " repaired");
        }
        return d;
    }

    public synchronized Device injectFault(long deviceId) {
        Device d = device(deviceId);
        if (d.status != DeviceStatus.FAULT) {
            setStatus(d, DeviceStatus.FAULT);
            log("alert", actor() + " injected a simulated fault: " + d.name + " in " + rooms.get(d.room.id).name);
            Room r = rooms.get(d.room.id);
            RoomTelemetry t = telemetry.get(r.id);
            evaluateRoomAlerts(r, t, devicesByRoom.get(r.id), t.people() > 0);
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
            log("action", "What-if by " + actor() + ": " + t.occupancyOverride + " people sent to " + r.name);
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
        alerts.acknowledge(alertId);
    }

    public synchronized void updateSettings(Dtos.SettingsRequest req) {
        if (req.speed() != null) {
            if (Arrays.stream(SPEEDS).noneMatch(s -> s == req.speed())) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Speed must be one of 1, 2, 5 or 10");
            }
            speed = req.speed();
        }
        if (req.paused() != null) paused = req.paused();
        if (req.smartMode() != null && req.smartMode() != smartMode) {
            smartMode = req.smartMode();
            log("action", actor() + (smartMode ? " enabled" : " disabled") + " smart energy mode");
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
                        r.posX, r.posY, r.width, r.height, BuildingConfig.areaM2(r.width, r.height, config.metresPerUnit()),
                        r.setpoint, SENSORS, dd));
            }
            fs.add(new Dtos.FloorDto(f.id, f.levelNo, f.name, rs));
        }
        return new Dtos.TwinModel(modelVersion, Dtos.DATA_SOURCE, b, fs);
    }

    public synchronized Dtos.Snapshot snapshot() {
        List<Dtos.RoomLive> rl = new ArrayList<>();
        for (Room r : rooms.values()) {
            RoomTelemetry t = telemetry.get(r.id);
            rl.add(new Dtos.RoomLive(r.id, round1(t.temperature), round1(t.humidity), (int) t.co2, t.people(),
                    Math.round(t.power), (int) t.lux, r.setpoint, t.occupancyOverride, (int) Math.round(t.ventilation * 100),
                    alerts.health(r.id), round1(t.energyKwh)));
        }
        List<Dtos.DeviceLive> dl = devices.values().stream()
                .map(d -> new Dtos.DeviceLive(d.id, d.status.name(), Math.round(deviceWatts.getOrDefault(d.id, 0.0))))
                .toList();
        return new Dtos.Snapshot(tick, modelVersion, Dtos.DATA_SOURCE, simTime.format(HHMM), simTime.format(DATE),
                round1(outdoorTemp), new Dtos.Settings(speed, paused, smartMode, props.seed()), scenarioStatus(),
                summary(), rl, dl, alerts.recent(40, 25), new ArrayList<>(log));
    }

    public synchronized List<Dtos.RoomPoint> roomHistory(long roomId) {
        room(roomId);
        return new ArrayList<>(telemetry.get(roomId).history);
    }

    public synchronized List<Dtos.BuildingPoint> buildingHistory() {
        return new ArrayList<>(buildingHistory);
    }

    public synchronized List<Dtos.AlertDto> allAlerts() {
        return alerts.all();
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
                (int) (co2Sum / Math.max(1, n)), on, fault, devices.size(), alerts.activeCount(), rooms.size());
    }

    // ------------------------------------------------------------------ predictions

    public record Now(LocalDateTime time, double powerKw, double energyKwh) {}

    public synchronized Now now() {
        Dtos.Summary s = summary();
        return new Now(simTime, s.powerKw(), energyKwh);
    }

    public synchronized Dtos.RoomForecast forecast(long roomId) {
        Room r = room(roomId);
        RoomTelemetry t = telemetry.get(roomId);
        return RoomForecaster.forecast(r, t, devicesByRoom.get(roomId), simTime, epochMin(simTime), ft ->
                evacuation ? 0 : t.occupancyOverride != null ? t.occupancyOverride
                        : (int) Math.round(occupancyModel.targetFraction(r.type, r.id, ft) * r.capacity));
    }

    /** Read-only view used by the assistant. */
    public synchronized Map<Long, List<Device>> devicesByRoomView() {
        Map<Long, List<Device>> m = new HashMap<>();
        devicesByRoom.forEach((k, v) -> m.put(k, List.copyOf(v)));
        return m;
    }

    // ------------------------------------------------------------------ helpers

    private static long epochMin(LocalDateTime t) {
        return t.toEpochSecond(ZoneOffset.UTC) / 60;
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
}
