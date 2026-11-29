# Setup guide

## 1. Install Java 21

Install a JDK 21 (e.g. Eclipse Temurin 21) and set `JAVA_HOME`:

```powershell
java -version        # should print 21.x
```

Maven does not need to be installed: `mvnw` / `mvnw.cmd` download the right version on first use.

## 2. Get the code

```powershell
git clone https://github.com/aaneyasabharwal/TwinSpace.git
cd TwinSpace
```

## 3. Run

```powershell
.\mvnw spring-boot:run
```

* The first start creates `./data/twinspace.mv.db`, seeds the building and the demo users, and generates 30 days of simulated history. This takes about 20–30 seconds including JVM start-up; requests wait until it finishes.
* Open <http://localhost:8080> and sign in (`operator` / `operator123`, see the README).
* Later starts reuse the database and resume the simulated clock.

### Profiles

| Profile | Command | Database |
|---|---|---|
| *(default)* | `.\mvnw spring-boot:run` | H2 file `./data/twinspace` (persistent) |
| `mem` | `.\mvnw spring-boot:run "-Dspring-boot.run.profiles=mem"` | H2 in memory (fresh every start) |
| `postgres` | `.\mvnw spring-boot:run "-Dspring-boot.run.profiles=postgres"` | PostgreSQL from `TWINSPACE_DB_URL`, `TWINSPACE_DB_USER`, `TWINSPACE_DB_PASSWORD` |

For PostgreSQL, first run `CREATE DATABASE twinspace;` and set the password environment variable. Never commit real passwords.

### A reproducible evaluation setup

```powershell
.\mvnw spring-boot:run "-Dspring-boot.run.arguments=--twinspace.sim.start-date=2026-03-04 --twinspace.sim.random-faults=false"
```

With the default seed this always produces the same history, and no random faults interrupt the demo. Delete `./data` first if a database already exists.

### Build a jar

```powershell
.\mvnw package                     # compiles, runs all tests, builds target\TwinSpace-0.0.1-SNAPSHOT.jar
java -jar target\TwinSpace-0.0.1-SNAPSHOT.jar
```

## Troubleshooting

| Problem | Fix |
|---|---|
| `Port 8080 was already in use` | Stop the other process, or add `--server.port=8081` |
| `Unable to delete ... TwinSpace-0.0.1-SNAPSHOT.jar` while building | The app is still running from that jar on Windows; stop it first |
| The page says "Can't reach the TwinSpace server" | The backend is not running; start it and reload |
| You want fresh data | Stop the app and delete the `data` folder |
| `Database may be already in use` (H2) | Another TwinSpace instance has the file open; stop it |
| H2 console | <http://localhost:8080/h2-console> (Admin role), JDBC URL `jdbc:h2:file:./data/twinspace`, user `sa`, empty password |
