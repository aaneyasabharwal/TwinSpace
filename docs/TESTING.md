# Testing

```powershell
.\mvnw test
```

Last full run: **89 tests, 0 failures, 0 errors, 0 skipped** (about 1 minute; most of it is Spring context start-up).

## Test configuration

`src/test/resources/application.properties` makes the integration tests deterministic:

* in-memory H2 (`create-drop`)
* seed `42`, start date `2026-03-04` (a Wednesday), 7 days of history
* `twinspace.sim.paused=true` and a 1-hour tick, so simulated time only moves when a test calls `/api/sim/advance`
* random faults off

## Suites

| Class | Kind | What it proves |
|---|---|---|
| `EnvironmentModelTest` (11) | Unit | ACs cool towards the setpoint and report load; rooms drift to outdoor without AC; people warm rooms; CO₂ rises with people, falls without them, and is far higher with failed ventilation; fans help; lights add 380 lux; daylight is zero at night; the heatwave adds exactly 7 °C; humidity stays bounded; device power follows load |
| `OccupancyModelTest` (17) | Unit | Every room type is empty at night and within 0–1; no classes at weekends, lunch or evening; the booking rate matches the timetable; the timetable is deterministic; weekends are quieter; period parsing |
| `AnomalyDetectorTest` (8) | Unit | Calm rooms are not flagged; too little history is never flagged; sudden temperature or CO₂ rises are flagged; jumps explained by a device switch or people arriving are ignored; the z-score floor; Holt smoothing follows flat and damped trends |
| `AlertBookTest` (5) | Unit | De-duplication, escalation clears acknowledgement, de-escalation follows the reading, resolution, rule explanations, unknown ids |
| `AnalyticsCalculationTest` (4) | Unit | Energy = power × 0.25 h per sample; weekend and "so far" flags; hourly averages; empty hours; forecast interpolation |
| `BuildingConfigTest` (6) | Unit | The demo building has 3 floors, 20–25 spaces and the required space types; it is labelled fictional and simulated; incidents reference real scenarios; overlapping rooms and duplicate codes are rejected |
| `ScenarioTest` (11) | Unit (fake `ScenarioContext`) | 8 scenarios with unique ids; **every scenario reverts exactly what it changed**; specific effects of each scenario; fallback to a room of the same type when a code is missing |
| `SimulationDeterminismTest` (4) | Engine with mocked repositories | Same seed gives an identical history; a different seed differs; one reading per room per 15 minutes; readings carry the scenario id during history incidents |
| `TwinApiIntegrationTest` (22) | Spring Boot + MockMvc + H2 | Security (401, 403 by role, CSRF); twin model labelled SIMULATED; idempotent seeding; history for every room; analytics from stored data, with parameter validation; incidents in analytics; forecasts; lights change lux and power and are persisted; a faulty device cannot be switched until repaired; 404s; scenario catalogue; ventilation failure → CO₂ > 1000 + alert → stop restores; equipment fault → faults + rising temperature → baseline repairs; empty-room waste → alert (also when the lab is busy at the start); high occupancy → over-capacity alert; the drill empties the building and ends by itself; heatwave; invalid requests → 400; assistant answers from data |
| `TwinSpaceApplicationTests` (1) | Smoke | The application context starts |

## Front-end verification (manual, browser)

Checked in Chromium at 1440×900, 1280×665 and 375×812 (mobile):

* sign-in, role badge, sign-out; a viewer has disabled controls and no Manage page
* overview 3D stack, floor navigation, room selection by mouse and keyboard (Tab + Enter)
* KPIs and plans update live without reloading the page; the connection pill shows Live or Paused
* scenario start from the UI → banner, LIVE nav badge, inspector shows ventilation 15% and CO₂ > 1000, then Return to normal
* alert center filters and explanations; analytics for 1/7/14/30 days; assistant answers
* restart with the file database resumes the clock without reseeding (no "Seeded" log line)

There is no automated browser test suite (e.g. Playwright). Adding one is listed under future work.
