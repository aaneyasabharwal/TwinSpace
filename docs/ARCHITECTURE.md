# Architecture

TwinSpace is a single Spring Boot application. It serves a plain-JavaScript front end and a REST + Server-Sent-Events API, and keeps the live digital twin in memory, backed by a relational database.

## Layers and packages

```
com.example.TwinSpace
├── config/      BuildingConfig (+ loader), TimetableConfig, SimProperties       ← configuration as typed records
├── domain/      JPA entities + Spring Data repositories, DataSeeder              ← persistence
├── scenario/    Scenario, ScenarioContext, AbstractScenario, 8 scenarios        ← what-if logic
├── sim/         TwinEngine (orchestrator), AlertBook, RoomForecaster,
│                AnalyticsService, AssistantService, HistoryWriter, StreamHub, Dtos
├── sim/model/   EnvironmentModel, OccupancyModel, AnomalyDetector, SimMath      ← pure maths, no Spring
├── admin/       AdminController + AdminService (building/room/device/user CRUD + validation)
├── security/    SecurityConfig, AuthController
└── web/         TwinController, ScenarioController, ApiExceptionHandler, WebConfig
```

| Layer | Responsibility | Examples |
|---|---|---|
| Controllers | HTTP mapping, request/response DTOs, nothing else | `TwinController`, `ScenarioController`, `AdminController` |
| Services | Business rules, validation, transactions | `AdminService`, `AnalyticsService`, `AssistantService` |
| Simulation | Live state, clock, physics orchestration, alerts | `TwinEngine`, `AlertBook`, `RoomForecaster` |
| Models | Pure functions, unit-testable | `EnvironmentModel`, `OccupancyModel`, `AnomalyDetector` |
| Scenarios | Polymorphic what-if behaviour behind an interface | `HeatwaveScenario`, `EquipmentFaultScenario` |
| Persistence | Entities, repositories, bulk writer | `Room`, `Device`, `SensorReadingRepository`, `HistoryWriter` |
| Configuration | Typed, validated settings | `BuildingConfig`, `SimProperties` |

## Class diagram (core)

```mermaid
classDiagram
  direction LR
  class TwinEngine {
    -Map~Long,Room~ rooms
    -Map~Long,RoomTelemetry~ telemetry
    -AlertBook alerts
    -RandomGenerator rnd
    -ActiveScenario active
    +load()
    +tick()
    +advance(minutes)
    +startScenario(id, minutes)
    +stopScenario()
    +setPower(deviceId, on)
    +snapshot() Snapshot
    +forecast(roomId) RoomForecast
    -step(minutes)
  }
  class ScenarioContext {
    <<interface>>
    +rooms() List~Room~
    +setOutdoorOffset(c)
    +setOccupancyOverride(room, n)
    +setVentilation(room, f)
    +setDeviceStatus(d, s)
    +resetToBaseline()
  }
  class Scenario {
    <<interface>>
    +id() String
    +apply(ctx)
    +revert(ctx)
  }
  class AbstractScenario {
    <<abstract>>
    #people(ctx, room, n)
    #ventilation(ctx, room, f)
    #device(ctx, d, status)
    #doApply(ctx)*
  }
  class HeatwaveScenario
  class VentilationFailureScenario
  class EquipmentFaultScenario
  class EnvironmentModel {
    <<utility>>
    +temperature(...) Thermal
    +co2(...) double
    +humidity(...) double
    +devicePower(...) double
  }
  class OccupancyModel {
    +targetFraction(type, roomId, time) double
  }
  class AnomalyDetector {
    <<utility>>
    +detect(history, capacity, lastChange) Optional~String~
  }
  class AlertBook {
    +raise(key, kind, severity, ...)
    +resolve(key, at)
    +acknowledge(id)
  }
  class AnalyticsService {
    +analytics(roomId, days) Analytics
    +buildingForecast() BuildingForecast
  }
  TwinEngine ..|> ScenarioContext : inner class ScenarioCtx
  TwinEngine o-- "8" Scenario
  Scenario <|.. AbstractScenario
  AbstractScenario <|-- HeatwaveScenario
  AbstractScenario <|-- VentilationFailureScenario
  AbstractScenario <|-- EquipmentFaultScenario
  TwinEngine --> EnvironmentModel
  TwinEngine *-- OccupancyModel
  TwinEngine --> AnomalyDetector
  TwinEngine *-- AlertBook
  AnalyticsService --> TwinEngine
```

The five other scenarios (`NormalDayScenario`, `HighOccupancyScenario`, `EmptyRoomWasteScenario`, `EnergySavingScenario`, `EmergencyDrillScenario`) extend `AbstractScenario` in the same way.

## One simulation step

```mermaid
sequenceDiagram
  participant S as @Scheduled tick (1 s)
  participant E as TwinEngine
  participant O as OccupancyModel
  participant P as EnvironmentModel
  participant A as AnomalyDetector / AlertBook
  participant DB as HistoryWriter → DB
  participant B as Browser (SSE)
  S->>E: tick()
  E->>E: advance clock by speed (simulated minutes); end expired scenario
  loop every room
    E->>O: targetFraction(type, room, time)
    E->>E: occupant behaviour (switch devices), smart mode, random faults
    E->>P: temperature / humidity / CO₂ / lux / device power
    E->>A: detect anomaly, evaluate alert rules
  end
  E->>DB: every 15 simulated minutes, one reading per room
  E->>B: snapshot (JSON) via StreamHub
```

## Request flow example: start a scenario

1. The browser sends `POST /api/scenarios/heatwave/start` with the CSRF header.
2. `SecurityConfig` checks the session and the OPERATOR/ADMIN role.
3. `ScenarioController.start` calls `TwinEngine.startScenario` (synchronized).
4. The engine ends any running scenario (`revert`), calls `HeatwaveScenario.apply(ctx)`, saves a `ScenarioRun`, logs the action and evaluates alerts.
5. Every later tick uses the new outdoor offset. When the duration expires, `step()` calls `revert` and stamps `endedAt`.

## Java and OOP concepts used

| Concept | Where |
|---|---|
| Classes, objects, encapsulation | Entities, `RoomTelemetry` (package-private state, only the engine touches it), `AlertBook` |
| Interfaces | `Scenario`, `ScenarioContext`, Spring Data repositories |
| Abstraction + inheritance (justified) | `AbstractScenario` holds the shared undo bookkeeping; 8 concrete scenarios override `doApply` / `doRevert` |
| Polymorphism | The engine holds a `Map<String, Scenario>` and calls `apply`/`revert` without knowing the concrete type |
| Composition | `TwinEngine` *has an* `AlertBook`, an `OccupancyModel` and a scenario context |
| Inner classes | `TwinEngine.ScenarioCtx` implements `ScenarioContext` with access to private state |
| Enums with behaviour | `RoomType` (daylight and ventilation factors), `DeviceType` (default watts), `Alert.Kind` (label + rule text), `Role` |
| Records | All DTOs, `BuildingConfig`, `TimetableConfig.Period`, `SimProperties`, `EnvironmentModel.Thermal` |
| Generics | `changeStructure(Supplier<T>)`, repositories, `Optional<T>` |
| Collections and streams | Analytics aggregation, `LinkedHashMap` model, `ArrayDeque` rolling history |
| Exceptions | `ResponseStatusException` for 400/404/409, `ApiExceptionHandler` (RFC 7807 problem details), fail-fast `BuildingConfig.validate()` |
| Dependency injection | Constructor injection everywhere; `List<Scenario>` injected automatically |
| Transactions | `@Transactional` seeding and admin changes; read-only analytics |
| Concurrency | The engine is `synchronized`; a `CountDownLatch` holds API calls until the twin is ready |

## Design decisions

* **In-memory live state + DB history.** The live twin changes every second for every room. Keeping it in memory and persisting a sample every 15 simulated minutes keeps the app fast and the database small.
* **Pure models.** The physics is a set of static functions with explicit inputs (noise is passed in), so it is easy to explain and to unit-test.
* **ScenarioContext facade.** Scenarios cannot reach into the engine, so adding a scenario means writing one class.
* **JDBC batch for history.** IDENTITY keys disable Hibernate batching, so the 65,000-row history is written with `JdbcTemplate.batchUpdate`.
* **SQL aggregates for analytics.** A 30-day query returns about 2,900 grouped rows instead of 65,000 entities.
* **No front-end framework.** The UI is about 1,400 lines of plain JavaScript with SVG, which keeps the project self-contained and easy to explain.
