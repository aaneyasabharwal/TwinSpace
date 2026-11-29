# Simulation model

> Everything described here produces **SIMULATED** data for a **fictional** building. The constants are plausible values chosen for a demonstration, not measurements of TIET or any other real campus.

## Time

* A tick happens every `twinspace.sim.tick-ms` (1 s) of real time and advances the simulated clock by the speed (1, 2, 5 or 10 minutes).
* Fast-forward (`POST /api/sim/advance`) runs up to 240 simulated minutes immediately, in 5-minute steps.
* The simulated "today" is `twinspace.sim.start-date`, or the most recent real weekday.

## Building configuration

`src/main/resources/building/demo-building.json` defines the building, floors, rooms (code, name, type, capacity, plan rectangle in a 1000 × 600 grid, optional setpoint and equipment), the timetable and the history incidents. `BuildingConfig.validate()` rejects duplicate codes, overlapping rooms and rooms outside the plan. One grid unit is 0.04 m, so a 300 × 240 room is about 115 m².

Each `RoomType` carries its baseline characteristics: a **daylight factor** (windows), a **ventilation factor**, and whether it is a scheduled teaching space.

## Occupancy (`OccupancyModel`)

Occupancy is the *target fraction of capacity* for a room at a time. People then drift towards that target (25% per simulated minute, faster during an evacuation) with a little noise.

| Room type | Rule |
|---|---|
| Lecture theatre / classroom | Weekdays in teaching periods (09–13, 14–17). Booked in 72% of hours; 55–95% full; 8% during the :50–:00 changeover |
| Seminar hall | As above, booked in 30% of hours |
| Labs | Weekday lab periods (10–13, 14–17:30), booked in 65%; 60–95% full |
| Meeting room | Office hours (09–18), booked in 40%; 50–90% full |
| Office | 75% in office hours, 30% at lunch, light on Saturday mornings |
| Library | 08–20, a bell curve peaking at 15:00, ×0.4 at weekends |
| Common space | Peaks at arrival (09:00), lunch (13:20) and departure (17:00) |
| Server room | Occasional technician visits |

Bookings use a deterministic hash of (room id, date, hour), so the same room has the same timetable every time the history is generated, and forecasts can look ahead.

**Occupant behaviour:** when a room is occupied, people switch on lights and fans (50% per step), ACs once the room is 1.5 °C above setpoint (40%), projectors, computers and lab equipment when enough people are present. When a room empties, the last person switches everything off in 75% of cases; otherwise about half of the devices are left on. Security switches off anything left on in empty rooms at 21:00. With **smart energy mode** on, devices in rooms empty for 15 minutes are switched off.

## Environment (`EnvironmentModel`)

Notation: `dt` is the step in minutes, `A` the normalised room area (plan area / 50,000; about 1.0 for an 80 m² room), and `v` the ventilation factor (1 normal, 0.15 failed).

**Outdoor temperature**

```
T_out = 30 + drift(day) + 5·sin(2π·(h − 9)/24) + scenarioOffset        drift ∈ [−2, +2] °C, deterministic per day
```

**Indoor temperature** (one step)

```
T ← T + (T_out − T)·min(1, (0.008 + 0.004·v)·dt)        envelope + fresh-air exchange
T ← T + 0.02·dt·Q/A                                     Q = people·0.1 kW + Σ device heat (kW)
if n working ACs are on:
    cap = n·0.22·dt/A;  removal = min(cap, max(0, T − setpoint));  T ← T − removal
    acLoad = removal / cap                              drives AC electrical power
T ← T + N(0, 0.03)
```

**Humidity** settles towards `68 − 16·[AC on] + 8·occupancy ratio + 6·(1 − v) − 6·[heatwave]` (clamped to 25–90%) at 5% per minute.

**CO₂** (mass balance)

```
e = (fans ? 0.08 : 0.06) · v · roomTypeVentilation        fresh-air exchange per minute
CO₂_eq = 420 + people·0.45 / (A·e)
CO₂ ← CO₂ + (CO₂_eq − CO₂)·min(1, e·dt) + N(0, 3)
```

So CO₂ rises with sustained occupancy and falls back to 420 ppm when the room empties or ventilation improves. A ventilation failure (v = 0.15) multiplies the equilibrium rise by about 6.7.

**Light:** `lux = daylight(h)·320·daylightFactor + 380·[lights on]`, where `daylight(h) = max(0, sin(π·(h − 6)/13))`.

**Power** per switched-on device:

| Device | Draw |
|---|---|
| AC | rated × (0.25 + 0.75·acLoad) |
| Computers | rated × (0.35 + 0.65·min(1, 1.4·occupancy ratio)) |
| Server racks | rated × (0.8 + 0.15·bell(hour, 14, 4) + noise) |
| Lab equipment, fume hoods, 3D printers | rated × (0.55 + 0.45·U(0,1)) duty cycle |
| Everything else | rated |

An empty room with devices on therefore draws power, which raises the energy-waste alert.

## Randomness and reproducibility

* One `SplittableRandom(seed)` drives every random draw: noise, behaviour and faults. Timetable bookings use a separate deterministic hash.
* On an empty database the engine starts at `liveDay − historyDays` and runs the same code path as the live twin. The result depends only on **seed + start date + building configuration**. `SimulationDeterminismTest` runs the engine twice and compares every reading.
* Live operation keeps using the same generator, so it evolves continuously; user actions naturally change the path from that point on.
* Set `twinspace.sim.random-faults=false` for a fully scripted demo.

## History generation

* Default: 30 days, a reading for each room every 15 simulated minutes (≈65,000 rows), written with JDBC batches of 500.
* **History incidents** (from the config) replay scenarios at fixed times: an equipment fault 26 days ago, a ventilation failure 19 days ago, an overnight energy waste 15 days ago, a heatwave 9 days ago, a high-occupancy event 6 days ago and a drill 3 days ago. Each reading stores the scenario id that was active, and each run is stored in `scenario_runs` with source `HISTORY`.
* The generated days have no operator, so a simulated maintenance crew repairs random faults after 3 hours. In the live twin, faults stay until someone repairs them.
* The engine generates history **only if `sensor_readings` is empty**. Otherwise it resumes 15 minutes after the latest reading and restores each room's last temperature, humidity, CO₂ and occupancy.

## Alert rules (`Alert`, `AlertBook`)

| Kind | Raised when | Severity | Clears |
|---|---|---|---|
| High temperature | Occupied room ≥ 29 °C (server room ≥ 26 °C, always) | Critical ≥ 32 °C (server ≥ 30 °C) | 0.7 °C below threshold |
| Air quality | CO₂ ≥ 1000 ppm | Critical ≥ 1500 ppm | < 950 ppm |
| Over capacity | People > capacity | Warning | People ≤ capacity |
| Energy waste | Room empty ≥ 30 min and ≥ 300 W of non-essential devices on | Info | Devices off or people return |
| Device fault | Device in FAULT state | Critical for server equipment, else Warning | Repaired |
| Anomaly | Rate of change of temperature (z > 5 and ≥ 0.06 °C/min) or CO₂ (z > 6 and ≥ 40 ppm/min) against the room's last ~60 samples, unless explained by a device switch or a large head-count change | Warning | 30 quiet minutes |

Alerts are **de-duplicated** by key (kind + room or device): a persisting condition updates one alert. Severity follows the reading up and down, and escalation clears an acknowledgement. Thresholds use hysteresis so a reading hovering at a limit does not flap.

## Forecasts

* **Room (60 min, 5-minute steps):** the last 2 h of temperature, CO₂ and power are resampled and projected with damped Holt smoothing (α 0.5, β 0.3, φ 0.85). Occupancy comes from the timetable, the scenario override or the evacuation. The forecaster adds plain-language insights (e.g. "projected to reach 29.4 °C by 14:20").
* **Building (6 h, 30-minute steps):** the average power for each hour of the day over the last 7 days, scaled by how today compares, with the ratio fading out over the horizon. It also projects today's total energy.

Both are heuristics and are labelled as forecasts in the UI.
