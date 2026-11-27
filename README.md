# TwinSpace: An Interactive Digital Twin Platform for Smart Building Monitoring, Analytics and Simulation

TwinSpace is a web-based digital twin of a college academic block. It is a virtual copy of a real building: you can see its floors, rooms and devices, and their simulated live conditions update every second.

## Features

| Feature | Where to find it |
|---|---|
| **Interactive 3D environment** | "Whole building" view: the floors are stacked in 3D. Hover a floor to lift it, click it to open the 2D floor plan. Rooms show the people in them (dots) and their devices (green = on, grey = off, red = fault). |
| **Live sensor simulation** | Every room has simulated temperature, humidity, CO₂, occupancy, light and power readings. They come from a simple physics model (outdoor weather, body heat, equipment heat, AC cooling and ventilation) plus a class timetable. |
| **Monitoring dashboard** | KPI strip, floor plans you can colour by any metric, a room inspector with device controls, an alerts panel and an activity log. Updates are pushed live with Server-Sent Events. |
| **Historical analytics** | "Analytics" view: average power and occupancy by hour of day, daily summaries, and a room ranking (energy, how much each room is used, hours too warm, hours of poor air). Readings are stored in the database every 15 simulated minutes. Two days of history are generated at first start. |
| **Anomaly alerts** | Threshold rules (high temperature, CO₂, over capacity, energy waste, device faults) plus a **statistical anomaly detector**. It flags a room whose temperature or CO₂ changes much faster than that room's normal pattern (rolling z-score). |
| **Predictions** | Each room has a one-hour forecast: damped Holt smoothing for temperature, CO₂ and power, and the timetable for occupancy. The building has a 6-hour power forecast from its hour-of-day history, and a projected energy total for the day. Forecasts appear as dashed lines plus "Outlook" tips. |
| **What-if simulations** | Heatwave (+7 °C outdoors), evacuation drill, a slider to send N people into a room, AC setpoint changes, injected device faults, Smart energy mode, and simulation speed or pause. |
| **AI assistant** | "Ask TwinSpace" button. It answers plain-language questions ("Which rooms need attention?", "How is the Chemistry Lab?", "Where can we save energy?") from live, historical and forecast data. It is **rule-based on purpose**, so AI is not a core dependency. The intent layer in `AssistantService` could later be swapped for an LLM. |

## Tech stack

- **Backend:** Java 17+, Spring Boot 4 (Spring MVC REST + SSE, Spring Data JPA, scheduling)
- **Database:** H2 in-memory by default (no setup). **PostgreSQL** with the `postgres` profile.
- **Frontend:** plain HTML, CSS and JavaScript (no build step), in `src/main/resources/static`

## Run it

Needs a JDK 17 or newer.

```powershell
./mvnw spring-boot:run
```

Open http://localhost:8080. The H2 console is at http://localhost:8080/h2-console (JDBC URL `jdbc:h2:mem:twinspace`, user `sa`).

### With PostgreSQL

```sql
CREATE DATABASE twinspace;
```

```powershell
$env:TWINSPACE_DB_PASSWORD = "your-password"
./mvnw spring-boot:run "-Dspring-boot.run.profiles=postgres"
```

`TWINSPACE_DB_URL` and `TWINSPACE_DB_USER` can also be set. With PostgreSQL the data survives restarts, and the simulated clock carries on from the last stored reading.

## REST API

| Method | Path | Purpose |
|---|---|---|
| GET | `/api/twin` | Building, floors, rooms (floor-plan geometry) and devices |
| GET | `/api/snapshot` | Current live state |
| GET | `/api/stream` | Server-Sent Events: a `snapshot` every tick |
| GET | `/api/history` · `/api/rooms/{id}/history` | Recent in-memory trend data |
| GET | `/api/analytics?days=7&roomId=` | Historical analytics from stored readings |
| GET | `/api/rooms/{id}/forecast` · `/api/forecast` | Predictions |
| POST | `/api/assistant` `{question, roomId}` | Twin Assistant |
| POST | `/api/devices/{id}/power` `{on}` · `/repair` · `/fault` | Device control and fault injection |
| PUT | `/api/rooms/{id}/setpoint` `{value}` · `/occupancy` `{value}` | AC setpoint and head-count scenario |
| POST | `/api/rooms/{id}/all-off` | Switch off a room |
| GET/POST | `/api/alerts` · `/api/alerts/{id}/ack` | Alerts |
| PUT | `/api/sim` `{speed, paused, smartMode, heatwave, evacuation}` | Simulation settings and scenarios |

## Code map

```
domain/   JPA entities (Building, Floor, Room, Device, SensorReading), repositories, DataSeeder (sample building)
sim/      TwinEngine (simulation, alerts, anomaly detection, room forecasts), AnalyticsService,
          AssistantService, Forecasting (Holt smoothing), StreamHub (SSE), Dtos
web/      TwinController (REST API)
static/   index.html, css/app.css, js/app.js
```
