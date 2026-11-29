# REST API

Base URL: `http://localhost:8080`. Responses are JSON. Every payload that carries readings includes `"dataSource": "SIMULATED"`.

## Authentication and roles

* Sign in: `POST /api/auth/login` (form fields `username`, `password`) returns **204** and a session cookie, or **401** `{"message": "Wrong username or password"}`.
* `GET /api/auth/me` returns the current user (and issues the `XSRF-TOKEN` cookie); **401** if not signed in.
* `POST /api/auth/logout` returns **204**.
* Every `POST`/`PUT`/`DELETE` needs the header `X-XSRF-TOKEN: <value of the XSRF-TOKEN cookie>`; without it you get **403**.

| Access | Rule |
|---|---|
| `/api/auth/**` | Public |
| `GET /api/**`, `POST /api/assistant` | Any signed-in user (Viewer, Operator, Admin) |
| Other `/api/**` | Operator or Admin |
| `/api/admin/**` | Admin |

Errors: **400** invalid input (RFC 7807 problem detail with `detail`), **401** not signed in, **403** wrong role or missing CSRF token, **404** unknown id, **409** conflicting state (e.g. switching on a faulty device, stopping when nothing runs).

## Twin

| Method | Path | Body / params | Returns |
|---|---|---|---|
| GET | `/api/twin` | | `TwinModel`: version, building, floors → rooms (geometry, `areaM2`, `sensors`, setpoint) → devices |
| GET | `/api/snapshot` | | `Snapshot`: tick, simulated time and date, outdoor temperature, settings (speed, paused, smartMode, seed), running `scenario` (or null), summary KPIs, per-room live readings (incl. `ventilationPct`, `health`), device states and watts, recent alerts, activity log |
| GET | `/api/stream` | | `text/event-stream`: a `snapshot` event every tick |
| GET | `/api/history` | | Building points for the live charts (last ~240 steps) |
| GET | `/api/rooms/{id}/history` | | Room points: time, temperature, humidity, CO₂, occupancy, power, lux |
| GET | `/api/rooms/{id}/forecast` | | 12 × 5-minute points, method, horizon, insights |
| GET | `/api/forecast` | | Building: 12 × 30-minute points, projected energy today, insights |

## Control (Operator/Admin)

| Method | Path | Body | Effect |
|---|---|---|---|
| POST | `/api/devices/{id}/power` | `{"on": true}` | Switch a device; **409** if faulty |
| POST | `/api/devices/{id}/fault` | | Inject a simulated fault (raises an alert immediately) |
| POST | `/api/devices/{id}/repair` | | Repair a faulty device |
| PUT | `/api/rooms/{id}/setpoint` | `{"value": 23.5}` | AC setpoint, clamped to 16–30 °C in 0.5 steps |
| PUT | `/api/rooms/{id}/occupancy` | `{"value": 80}` or `{"value": null}` | What-if head-count (≤ 150% of capacity) or back to the timetable |
| POST | `/api/rooms/{id}/all-off` | | Switch off all non-essential devices |
| PUT | `/api/sim` | `{"speed": 5, "paused": false, "smartMode": true}` | Simulation settings; speed must be 1, 2, 5 or 10 |
| POST | `/api/sim/advance?minutes=30` | | Fast-forward 1–240 simulated minutes; returns the new snapshot |
| POST | `/api/alerts/{id}/ack` | | Acknowledge an alert |

## Scenarios

| Method | Path | Access | Notes |
|---|---|---|---|
| GET | `/api/scenarios` | any | The 8 scenarios: id, title, description, expectedEffects, category, defaultDurationMinutes, baseline |
| GET | `/api/scenarios/status` | any | `{"active": {...} or null, "recent": [runs]}` |
| POST | `/api/scenarios/{id}/start` | Operator | Body optional: `{"durationMinutes": 60}` (0 = until stopped, max 1440). Starting `normal-day` restores the baseline |
| POST | `/api/scenarios/stop` | Operator | **409** if nothing is running |

Scenario ids: `normal-day`, `high-occupancy`, `heatwave`, `ventilation-failure`, `equipment-fault`, `empty-room-waste`, `energy-saving`, `emergency-drill`.

## Analytics and assistant

| Method | Path | Notes |
|---|---|---|
| GET | `/api/analytics?days=7&roomId=12` | `days` ∈ {1, 3, 7, 14, 30}; `roomId` optional. Returns samples, hourly (24 entries: avg temperature, occupancy, kW, CO₂, lux), daily (energy kWh, peak kW, temperatures, max CO₂, peak people, weekend flag), room ranking (energy, utilisation 9–17, hot hours, poor-air hours, avg °C, max CO₂), incidents (scenario runs), insights |
| GET | `/api/alerts` | Every alert this session, newest first, with `kindLabel` and `rule` explanation |
| POST | `/api/assistant` | `{"question": "Which rooms need attention?", "roomId": null}` returns `{answer, rooms[], suggestions[]}` |

## Admin (`/api/admin`)

`GET /meta` · `PUT /building` · `POST/PUT/DELETE /floors[/{id}]` · `POST/PUT/DELETE /rooms[/{id}]` · `POST/PUT/DELETE /devices[/{id}]` · `GET/POST/PUT/DELETE /users[/{id}]`.

Validation includes: rooms inside the plan, not overlapping the corridor or other rooms, at least 80 × 80 units, unique codes, setpoint 16–30 °C; device power 1 W – 50 kW; usernames `[a-z0-9._-]{3,32}`; passwords 8–72 characters. An admin cannot demote, disable or delete themselves, or remove the last active admin. Changing a user's role, status or password signs them out.

## Example (PowerShell)

```powershell
$s = New-Object Microsoft.PowerShell.Commands.WebRequestSession
Invoke-WebRequest http://localhost:8080/api/auth/me -WebSession $s -SkipHttpErrorCheck | Out-Null
$xsrf = ($s.Cookies.GetCookies("http://localhost:8080") | Where-Object Name -eq "XSRF-TOKEN").Value
Invoke-WebRequest http://localhost:8080/api/auth/login -Method Post -WebSession $s -Headers @{ "X-XSRF-TOKEN" = $xsrf } -Body @{ username = "operator"; password = "operator123" } | Out-Null
Invoke-RestMethod http://localhost:8080/api/scenarios/heatwave/start -Method Post -WebSession $s -Headers @{ "X-XSRF-TOKEN" = $xsrf } -ContentType application/json -Body '{"durationMinutes":60}'
```

(`-SkipHttpErrorCheck` needs PowerShell 7; in Windows PowerShell 5.1 wrap the first call in `try { } catch { }`.)
