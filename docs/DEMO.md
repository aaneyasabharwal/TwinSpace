# Evaluation demo (6 minutes)

## Before the evaluation (5 minutes earlier)

1. Start from a known state, so every run of the demo looks the same:

   ```powershell
   Remove-Item -Recurse -Force .\data -ErrorAction SilentlyContinue
   .\mvnw spring-boot:run "-Dspring-boot.run.arguments=--twinspace.sim.start-date=2026-03-04 --twinspace.sim.random-faults=false"
   ```

   Seed `20260302` + start date `2026-03-04` + no random faults = the same history, the same timetable and the same starting state every time.
2. Open <http://localhost:8080> in a maximised browser window (1440 px wide or more looks best).
3. Keep a second tab open on the README, for questions about the architecture.

## Script

| Time | Click | Say |
|---|---|---|
| **0:00** | Sign-in page | "TwinSpace is a digital twin of an academic building. Everything you see is **simulated**: the building is fictional and Thapar-inspired, not real TIET data, and the UI labels it as simulated everywhere. It has three roles." Click **Operator**, then **Sign in**. |
| **0:30** | **Overview** | "This is the live building: 3 floors, 23 spaces, 136 devices. The top row shows power, energy today, occupancy, temperature, CO₂, devices and alerts. These update every second over Server-Sent Events, without reloading the page. The simulated clock runs at 2 minutes per second." Point at the clock, the *Live* pill and the 6-hour **Forecast**. |
| **1:00** | Hover a slab, then click **First Floor** | "Each floor is a 2D plan drawn to scale from the building configuration file. Rooms are coloured by temperature; the dots are people and the circles are devices." Switch *Colour rooms by* → **CO₂**, then **Occupancy**. |
| **1:30** | Click **Computer Lab A** | "The inspector shows the room's type, capacity, area and its six simulated sensors, then live readings, devices, alerts, a 60-minute forecast and trend charts." |
| **2:00** | Toggle **Ceiling lights** off and on; click ⏩ **fast-forward** | "Device control changes the physics. With the lights off, light level and power drop immediately; switching an AC changes temperature and power. Fast-forward jumps 30 simulated minutes." |
| **2:30** | **Scenarios** → **Equipment fault** → **Start** → ⏩ twice | "Scenarios change the simulation's inputs. Here all three ACs in Lecture Theatre LT-1 fail during a 100-student lecture." The purple banner appears. "The ACs show as faulty, and the room heats past 29 °C, then 32 °C." |
| **3:15** | Bell icon → **Alert center** | "Alerts are rule-based and explainable." Open **Why was this raised?** "They're de-duplicated per room and rule, and clear with hysteresis. There's also a statistical anomaly detector that flags readings changing much faster than the room's normal pattern." Click **Repair** on a device-fault alert, then **Return to normal** in the banner. |
| **4:00** | **Analytics** → **30 days** | "Analytics are SQL aggregates over 30 days of stored, simulated readings, about 65,000 rows. Weekdays use about twice the energy of weekends; peak demand is around midday. The history contains six deliberate incidents, listed at the bottom, which explain the spikes." Click a room in **Rooms compared**. |
| **4:45** | **Scenarios** → **Ventilation failure** → **Start** → ⏩ twice → **First Floor** → **Computer Lab A** | "Ventilation is cut to 15%, and CO₂ climbs past 1000 ppm. That's the mass-balance model reacting, not a label." |
| **5:15** | **Ask TwinSpace** → *Is this real sensor data?* → *Is a scenario running?* → *Which rooms need attention?* | "The assistant is rule-based, with no external AI. Its answers are computed from the twin's live, historical and forecast data." |
| **5:45** | (Optional) In a terminal: stop the app with Ctrl+C, start it again, sign in | "Data persists in the database. After a restart the clock resumes where it stopped, and nothing is reseeded or duplicated." |
| **6:00** | | Wrap up: "Spring Boot, layered architecture, a seeded deterministic simulation, eight polymorphic scenarios, 89 automated tests." |

### If something goes wrong

* **A random fault appears:** you started without `random-faults=false`. Just repair it; it's a feature.
* **The page shows "Can't reach the server":** the backend stopped; restart it and reload.
* **The numbers differ from a previous run:** check that you deleted `./data` and used the same start date.

## Viva preparation

**"Walk us through the architecture."** It's a layered Spring Boot app. Controllers only map HTTP. Services hold business rules (`AdminService`, `AnalyticsService`, `AssistantService`). `TwinEngine` is the simulation orchestrator: it keeps the live state in memory, advances a clock on a `@Scheduled` tick, and pushes snapshots over SSE. The maths is in pure classes (`EnvironmentModel`, `OccupancyModel`, `AnomalyDetector`) that don't depend on Spring. History goes to the database every 15 simulated minutes; analytics query it with aggregate SQL.

**Key classes to know:**

| Class | One-line explanation |
|---|---|
| `TwinEngine` | Owns the live twin and the clock; one `step()` updates every room, then evaluates alerts |
| `EnvironmentModel` | The physics: temperature, humidity, CO₂ mass balance, light, device power |
| `OccupancyModel` | Synthetic timetable → expected people per room per time (deterministic hash) |
| `Scenario` / `AbstractScenario` / `ScenarioContext` | Interface + abstract base with undo bookkeeping + a narrow facade the engine implements |
| `AlertBook` / `Alert` | Alert lifecycle: raise, de-duplicate, escalate, resolve, acknowledge; rules documented on the enum |
| `AnomalyDetector` | Rolling z-score on the rate of change of temperature and CO₂ |
| `RoomForecaster`, `Forecasting` | Damped Holt smoothing + timetable for the 60-minute forecast |
| `AnalyticsService` | SQL aggregates → hourly, daily, room ranking, insights, 6-hour building forecast |
| `DataSeeder`, `BuildingConfig` | Seeds the fictional building from JSON, only into an empty database |
| `HistoryWriter` | JDBC batch inserts for 65k history rows (IDENTITY keys disable JPA batching) |
| `SecurityConfig` | Session login, CSRF for the SPA, role rules per URL |

**Likely questions:**

* *Where is polymorphism?* The engine holds `Map<String, Scenario>` and calls `apply`/`revert`; eight subclasses behave differently. Spring injects them as a `List<Scenario>`.
* *Why an abstract class and an interface?* The interface is the contract (and lets tests use fakes); the abstract class removes duplicated undo code. Inheritance is used only where code really is shared.
* *How is it reproducible?* One seeded `SplittableRandom` plus a deterministic timetable hash. `SimulationDeterminismTest` runs the engine twice and compares every reading.
* *How do you avoid duplicate seed data?* Seeding and history generation both check that their tables are empty; on restart the clock resumes after the last stored reading. This is covered by a test.
* *Why is it thread-safe?* Engine methods are `synchronized`; snapshots are built under the lock and published after it; a `CountDownLatch` blocks API calls until start-up finishes.
* *Is the data real?* No. It's a fictional building with synthetic readings, labelled throughout, and the assistant says so too.
* *What would you do next?* Real sensor ingestion behind the same engine, calibrating the physics, learned forecasts, and browser end-to-end tests.
