# TwinSpace

**An interactive digital twin platform for smart building monitoring, analytics and simulation.**

TwinSpace is a virtual copy of an academic building. It lets you watch the building live, floor by floor and room by room, inspect conditions and equipment, investigate alerts and anomalies, study 30 days of history, read short-term forecasts, and run *what-if* scenarios that change how the building behaves.

> [!IMPORTANT]
> **All data in TwinSpace is SIMULATED.** The building is a fictional, Thapar-inspired academic block. Its layout, room counts, capacities, equipment and timetable are illustrative demo values, **not** real TIET infrastructure or measurements. Every reading comes from a seeded simulation model, and the UI labels it as simulated.

![Java 21](https://img.shields.io/badge/Java-21-1d2940) ![Spring Boot 4](https://img.shields.io/badge/Spring%20Boot-4.2-2f8a4c) ![Tests](https://img.shields.io/badge/tests-89%20passing-2f8a4c) ![Data](https://img.shields.io/badge/data-simulated-6250d6)

| Building overview | Floor plan + room inspector during a scenario |
|---|---|
| ![Overview](docs/screenshots/02-overview.jpg) | ![Floor and inspector](docs/screenshots/03-floor-room-inspector.jpg) |
| **What-if scenarios** | **Alert center** |
| ![Scenarios](docs/screenshots/04-scenarios.jpg) | ![Alerts](docs/screenshots/05-alert-center.jpg) |
| **30-day analytics** | **Rule-based assistant** |
| ![Analytics](docs/screenshots/06-analytics.jpg) | ![Assistant](docs/screenshots/07-assistant.jpg) |

*Screenshots are taken from the running application at 1280×665, with the simulated data from seed 20260302.*

<!-- Demo video: record the 6-minute walkthrough in docs/DEMO.md and link it here. -->

---

## Contents

[Problem statement](#problem-statement) · [Objectives](#objectives) · [Features](#features) · [Architecture](#architecture) · [Technology](#technology-stack) · [Simulation and synthetic data](#simulation-and-synthetic-data) · [Scenarios](#scenarios) · [Database](#database) · [Getting started](#getting-started) · [Configuration](#configuration) · [API](#api) · [Testing](#testing) · [Demo accounts](#demo-accounts) · [Limitations](#limitations) · [Future work](#future-improvements) · [Documentation](#documentation)

## Problem statement

Campus buildings waste energy (devices left running in empty rooms, over-cooled spaces), and they suffer comfort and air-quality problems (crowded rooms, failed ventilation). Facilities teams usually see these problems late, scattered across separate systems. A **digital twin** brings the building's structure, live state and history into one model you can explore, analyse and experiment with, without touching the real building.

## Objectives

1. Model a multi-storey academic building: floors, rooms, devices and sensors.
2. Generate **realistic, internally consistent, reproducible** synthetic sensor data, with readings that influence each other.
3. Visualise the building live (3D overview, 2D floor plans) and let operators control devices.
4. Detect problems with explainable rules and a statistical anomaly detector.
5. Provide historical analytics and short-term forecasts computed from stored data.
6. Simulate what-if scenarios that drive the physics rather than just relabelling the UI.
7. Demonstrate solid Java / Spring Boot engineering: OOP, layered architecture, validation, security and tests.

## Features

| Area | What you can do |
|---|---|
| **Overview** | 3D stacked-floor view of the building, building KPIs (power, energy, occupancy, temperature, CO₂, devices, alerts), per-floor summary, 6-hour forecast, live building trends. |
| **Floors** | 2D floor plans with rooms drawn to scale. Colour rooms by temperature, occupancy, CO₂, power or alert status. People and device states are drawn live. Keyboard accessible. |
| **Room inspector** | Type, floor, capacity, area, sensors, ventilation; live temperature, humidity, CO₂, occupancy, power and light; device list with on/off, fault injection and repair; active alerts; 60-minute forecast; live trend charts. |
| **Device control** | Switching devices changes the physics: AC affects temperature and power, lights affect lux and power, faults stop a device and raise alerts. |
| **What-if controls** | Change the AC setpoint, force a head-count, switch a whole room off, inject faults. |
| **Scenarios** | Eight reproducible scenarios with a duration, live status, banner, *Return to normal*, and a persisted run history. |
| **Alert center** | Filter by status, severity and type. Each alert explains the rule that raised it. Acknowledge, repair, or jump to the room. |
| **Analytics** | 1, 7, 14 or 30 days for the building or one room: daily energy (weekday/weekend), hourly power, occupancy, temperature and CO₂ profiles, room comparison, daily table, simulated-incident list, generated insights. |
| **Forecasts** | Room: damped Holt smoothing over the last 2 h, plus the timetable, for the next 60 min. Building: hour-of-day profile adjusted to today, for the next 6 h. Clearly labelled as forecasts. |
| **Assistant** | A **rule-based** assistant (no external AI) that answers from twin data: status, rooms, alerts, energy, air, occupancy, scenarios, forecasts, and where the data comes from. |
| **Roles** | Viewer (read-only), Operator (control and scenarios), Admin (also edits the building, rooms, devices and users). |
| **Live updates** | Server-Sent Events push a snapshot every second; the page updates in place without reloading. |
| **Persistence** | H2 file database by default. Restarting resumes the simulated clock after the last stored reading instead of regenerating data. PostgreSQL is supported. |

## Architecture

```mermaid
flowchart LR
  subgraph Browser
    UI[index.html + app.js + admin.js<br/>SVG floor plans, charts]
  end
  subgraph "Spring Boot application"
    SEC[Spring Security<br/>session + CSRF + roles]
    C1[TwinController]
    C2[ScenarioController]
    C3[AdminController]
    C4[AuthController]
    ENG[TwinEngine<br/>simulation orchestrator]
    MOD[EnvironmentModel · OccupancyModel<br/>AnomalyDetector · RoomForecaster · AlertBook]
    SCN[Scenario beans<br/>8 implementations]
    AN[AnalyticsService]
    AS[AssistantService]
    ADM[AdminService]
    HW[HistoryWriter<br/>JDBC batch]
    CFG[BuildingConfig<br/>demo-building.json]
  end
  DB[(H2 file / PostgreSQL)]
  UI -- REST + SSE --> SEC --> C1 & C2 & C3 & C4
  C1 --> ENG & AN & AS
  C2 --> ENG
  C3 --> ADM --> ENG
  ENG --> MOD
  ENG -- ScenarioContext --> SCN
  ENG --> HW --> DB
  AN -- aggregate queries --> DB
  ENG -- JPA --> DB
  CFG --> ENG
```

* **`TwinEngine`** owns the in-memory model and advances the simulated clock. The physics, occupancy, anomaly detection, alert bookkeeping and forecasting live in small, separately testable classes.
* **Scenarios** only see the narrow `ScenarioContext` interface, never the engine's internals.
* **Analytics** run as SQL aggregates over stored readings, never on front-end constants.

More detail, including the class diagram, is in [docs/ARCHITECTURE.md](docs/ARCHITECTURE.md).

## Technology stack

| Layer | Technology |
|---|---|
| Language | Java 21 (records, enums with behaviour, switch expressions, text blocks, `RandomGenerator`) |
| Framework | Spring Boot 4.2: Web MVC, Data JPA (Hibernate 7), Security, scheduling, configuration properties |
| Database | H2 (file by default, in-memory profile), PostgreSQL profile |
| Front end | Plain HTML, CSS and JavaScript with hand-written SVG charts and floor plans (no framework, no CDN) |
| Live updates | Server-Sent Events |
| Tests | JUnit 5, Mockito, Spring MockMvc, Spring Security Test |
| Build | Maven wrapper |

## Simulation and synthetic data

Full model: [docs/SIMULATION.md](docs/SIMULATION.md).

* **Building configuration** lives in [`demo-building.json`](src/main/resources/building/demo-building.json): 3 floors and 23 spaces (lecture theatres, classrooms, computer and science labs, faculty rooms, a meeting room, a library, common spaces, a server room, restrooms) with plan geometry, capacities, setpoints, equipment, the timetable and the history incidents. The engine has no hard-coded rooms.
* **Occupancy** follows a synthetic weekday timetable (teaching periods, lab sessions, office hours, weekend factor) with deterministic, per-room bookings.
* **Temperature** drifts towards outdoor (faster with more ventilation), is warmed by people and equipment, and is cooled by working ACs towards their setpoint. Outdoor temperature follows a daily curve with day-to-day drift.
* **Humidity** settles towards a target that ACs lower and people or poor ventilation raise.
* **CO₂** is a mass balance between occupants and fresh air: it rises with sustained occupancy and falls when ventilation improves.
* **Light** is daylight through the windows plus ceiling lights.
* **Power** is the sum of switched-on devices. Each device has a load model (AC effort, computer usage, server load, lab duty cycle).
* **Seeded and reproducible:** one `SplittableRandom` seeded from `twinspace.sim.seed` drives every random choice. The same seed, start date and building always generate the same history; this is verified by a test.
* **30 days of history** are generated on first start (≈65,000 readings, written with JDBC batches) and include **six deliberate incidents** (AC failure, ventilation failure, an overnight energy waste, a heatwave day, a packed event and a drill). Each reading records which scenario was running.
* **No duplicates:** seeding only runs on an empty database, and a restart resumes after the last stored reading.

## Scenarios

| Scenario | Trigger and effect | Default duration |
|---|---|---|
| **Normal academic day** | Baseline: ends any scenario, clears overrides, repairs faults, normal weather. | n/a |
| **High occupancy event** | Seminar Hall at 115% and LT-1 at 110% capacity; Lab A and the library are full. Over-capacity and CO₂ alerts. | 90 min |
| **Heatwave** | Outdoor temperature +7 °C. Rooms warm up, AC load rises. | 4 h |
| **Ventilation failure** | Fresh air in Lab A and Classroom 104 drops to 15% while both are busy. CO₂ passes 1000 ppm. | 2 h |
| **Equipment fault** | All three ACs in LT-1 fail during a 100-student lecture. Device-fault, high-temperature and anomaly alerts. | 2 h |
| **Empty room energy waste** | Lab B is empty with everything on and smart mode paused. Energy-waste alert after 30 min. | 90 min |
| **Energy saving mode** | Smart shut-off on and setpoints at 25.5 °C (except the server room). | until stopped |
| **Emergency drill** | Everyone evacuates; occupancy and CO₂ fall; people return afterwards. | 30 min |

Scenarios change the simulation's **inputs**, so their effects appear in readings, alerts, forecasts and stored history. Each one records what it changed and reverts exactly that. Runs are stored in `scenario_runs`.

## Database

Full ER diagram: [docs/DATABASE.md](docs/DATABASE.md).

```mermaid
erDiagram
  BUILDINGS ||--o{ FLOORS : has
  FLOORS ||--o{ ROOMS : has
  ROOMS ||--o{ DEVICES : contains
  ROOMS ||--o{ SENSOR_READINGS : "room_id (logical)"
  APP_USERS
  SCENARIO_RUNS
```

## Getting started

**Requirements:** JDK 21 (set `JAVA_HOME`). Maven is not needed, because the wrapper downloads it.

```powershell
git clone https://github.com/aaneyasabharwal/TwinSpace.git
cd TwinSpace
.\mvnw spring-boot:run
```

Open <http://localhost:8080> and sign in with a [demo account](#demo-accounts). The first start generates 30 days of history (about 20–30 s including JVM start-up); later starts reuse it.

Other ways to run it:

```powershell
# Build a jar, run the tests, then start it
.\mvnw package
java -jar target\TwinSpace-0.0.1-SNAPSHOT.jar

# Throw-away in-memory database (history regenerated each start)
.\mvnw spring-boot:run "-Dspring-boot.run.profiles=mem"

# PostgreSQL (create the database first: CREATE DATABASE twinspace;)
$env:TWINSPACE_DB_PASSWORD = "your-password"
.\mvnw spring-boot:run "-Dspring-boot.run.profiles=postgres"
```

To start again from scratch, stop the app and delete the `data` folder.

Step-by-step setup and troubleshooting: [docs/SETUP.md](docs/SETUP.md).

## Configuration

All settings live in [`application.properties`](src/main/resources/application.properties) and can be overridden with `--name=value` or environment variables.

| Property | Default | Meaning |
|---|---|---|
| `twinspace.sim.seed` | `20260302` | Random seed; same seed + date gives the same history |
| `twinspace.sim.history-days` | `30` | Days of history generated on first start (0–90) |
| `twinspace.sim.start-date` | *(empty)* | Simulated "today" (`yyyy-MM-dd`); empty = most recent real weekday |
| `twinspace.sim.speed` | `2` | Simulated minutes per tick (1, 2, 5, 10) |
| `twinspace.sim.tick-ms` | `1000` | Real milliseconds per tick |
| `twinspace.sim.random-faults` | `true` | Rare random device faults; `false` for a fully scripted demo |
| `twinspace.demo-users` | `true` | Create the demo accounts on an empty database |
| `twinspace.building-config` | `classpath:building/demo-building.json` | Building description to seed from |
| `TWINSPACE_DB_URL` / `_USER` / `_PASSWORD` | local defaults | PostgreSQL connection (postgres profile) |

## API

All endpoints are under `/api`. Reads need any signed-in user, changes need **Operator** or **Admin**, and `/api/admin/**` needs **Admin**. State-changing requests need the `X-XSRF-TOKEN` header (from the `XSRF-TOKEN` cookie). Full reference: [docs/API.md](docs/API.md).

| Method | Path | Purpose |
|---|---|---|
| GET | `/api/twin` | Building structure (floors, rooms, devices) |
| GET | `/api/snapshot` · `/api/stream` | Live state · Server-Sent Events feed |
| GET | `/api/rooms/{id}/history` · `/forecast` | Live trend · 60-minute forecast |
| PUT | `/api/rooms/{id}/setpoint` · `/occupancy` | AC setpoint · what-if head-count |
| POST | `/api/devices/{id}/power` · `/fault` · `/repair` | Device control |
| GET | `/api/analytics?days=1\|7\|14\|30&roomId=` | Historical analytics |
| GET | `/api/forecast` | Building 6-hour forecast |
| GET/POST | `/api/scenarios` · `/{id}/start` · `/stop` · `/status` | Scenarios |
| PUT/POST | `/api/sim` · `/api/sim/advance?minutes=` | Speed, pause, smart mode · fast-forward |
| GET/POST | `/api/alerts` · `/api/alerts/{id}/ack` | Alerts |
| POST | `/api/assistant` | Ask the rule-based assistant |
| * | `/api/admin/**` | Building, floor, room, device and user management |

## Testing

```powershell
.\mvnw test
```

**89 tests**: unit tests for the physics, occupancy model, anomaly detector, forecasting, alert lifecycle, analytics arithmetic, building configuration and every scenario (against a fake `ScenarioContext`); a determinism test that runs the real engine on mocked repositories twice; and MockMvc integration tests covering security, seeding, analytics, forecasts, device control, every scenario's effect on readings and alerts, validation and the assistant. Details: [docs/TESTING.md](docs/TESTING.md).

## Demo accounts

> [!WARNING]
> These **demo credentials** exist only for local evaluation. Set `twinspace.demo-users=false` (and create real accounts on the Manage page) before running TwinSpace anywhere shared.

| Role | Username | Password | Can |
|---|---|---|---|
| Admin | `admin` | `admin123` | Everything, plus manage the building, rooms, devices and users |
| Operator | `operator` | `operator123` | Monitor, control devices, run scenarios, acknowledge alerts |
| Viewer | `viewer` | `viewer123` | View the dashboard and analytics (read-only) |

Passwords are stored as BCrypt hashes. A 6-minute evaluation script is in [docs/DEMO.md](docs/DEMO.md).

## Limitations

* **Synthetic data only.** The physics is deliberately simple and has not been calibrated against a real building; numbers are plausible, not accurate.
* Forecasts are heuristics (smoothing plus timetable), not validated predictive models.
* The assistant matches keywords; it does not understand free-form language.
* One building per installation; the simulation runs in a single process (no clustering).
* Sessions are in memory, so restarting the server signs everyone out.
* A scenario running when the server stops is not resumed: its run is closed on the next start, but any devices it broke stay faulty and any setpoints it changed (energy saving) stay changed. Stop scenarios before shutting down, or use *Normal academic day* (repairs faults) and the setpoint control afterwards.
* This is an academic demonstration project and is **not** hardened for production (no rate limiting, HTTPS setup or audit log).

## Future improvements

* Connect to real sensors (MQTT or BACnet) behind the same `TwinEngine` interface, with simulated and real data clearly separated.
* Calibrate the thermal model against measured data, and add per-room thermal mass.
* Learned forecasts (e.g. gradient boosting on the stored history) with backtesting.
* Multi-building support and a proper 3D (WebGL) model.
* Scheduled scenarios and comparison of two scenario runs.

## Documentation

| Document | Contents |
|---|---|
| [docs/ARCHITECTURE.md](docs/ARCHITECTURE.md) | Layers, packages, class diagram, request flow, OOP concepts |
| [docs/SIMULATION.md](docs/SIMULATION.md) | Equations, occupancy model, seeding, history generation, alert rules |
| [docs/DATABASE.md](docs/DATABASE.md) | ER diagram, tables, keys, indexes, seeding and restart behaviour |
| [docs/API.md](docs/API.md) | Every endpoint with roles, parameters and examples |
| [docs/SETUP.md](docs/SETUP.md) | Installation, profiles, troubleshooting |
| [docs/TESTING.md](docs/TESTING.md) | Test suite structure and how to run it |
| [docs/DEMO.md](docs/DEMO.md) | 5–7 minute evaluation script and viva notes |

## Contributors

* Aaneya Sabharwal ([@aaneyasabharwal](https://github.com/aaneyasabharwal))

## License

No license has been chosen yet, so all rights are reserved by the author. Add a `LICENSE` file (e.g. MIT) if you want others to reuse the code.
