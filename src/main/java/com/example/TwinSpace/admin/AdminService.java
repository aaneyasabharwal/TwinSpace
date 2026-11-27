package com.example.TwinSpace.admin;

import com.example.TwinSpace.domain.*;
import com.example.TwinSpace.sim.TwinEngine;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.session.SessionInformation;
import org.springframework.security.core.session.SessionRegistry;
import org.springframework.security.core.userdetails.UserDetails;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

/**
 * Admin-only management of the building structure and user accounts. Structure changes go through
 * {@link TwinEngine#changeStructure} so the running twin picks them up immediately.
 */
@Service
public class AdminService {

    // ---- request / response shapes ----
    public record Option(String value, String label, String description, Double defaultWatts) {}
    public record Meta(List<Option> roomTypes, List<Option> deviceTypes, List<Option> roles) {}
    public record BuildingRequest(String name, String campus, String description) {}
    public record FloorRequest(Integer level, String name) {}
    public record RoomRequest(Long floorId, String code, String name, String type, Integer capacity,
                              Double x, Double y, Double w, Double h, Double setpoint, Boolean standardDevices) {}
    public record DeviceRequest(Long roomId, String name, String type, Double ratedWatts) {}
    public record UserRequest(String username, String displayName, String role, String password, Boolean enabled) {}
    public record UserDto(long id, String username, String displayName, String role, String roleLabel,
                          boolean enabled, boolean you) {}
    public record Created(long id) {}

    /** Floor-plan grid: rooms sit inside the outline and keep clear of the corridor band. */
    static final double MIN_X = 12, MAX_X = 988, MIN_Y = 12, MAX_Y = 588, CORRIDOR_TOP = 266, CORRIDOR_BOTTOM = 334;

    private final BuildingRepository buildings;
    private final FloorRepository floors;
    private final RoomRepository rooms;
    private final DeviceRepository devices;
    private final AppUserRepository users;
    private final PasswordEncoder encoder;
    private final SessionRegistry sessions;
    private final TwinEngine engine;

    public AdminService(BuildingRepository buildings, FloorRepository floors, RoomRepository rooms,
                        DeviceRepository devices, AppUserRepository users, PasswordEncoder encoder,
                        SessionRegistry sessions, TwinEngine engine) {
        this.buildings = buildings;
        this.floors = floors;
        this.rooms = rooms;
        this.devices = devices;
        this.users = users;
        this.encoder = encoder;
        this.sessions = sessions;
        this.engine = engine;
    }

    public Meta meta() {
        return new Meta(
                Arrays.stream(RoomType.values()).map(t -> new Option(t.name(), t.label, null, null)).toList(),
                Arrays.stream(DeviceType.values()).map(t -> new Option(t.name(), t.label,
                        t.alwaysOn ? "Runs 24×7" : null, t.defaultWatts)).toList(),
                Arrays.stream(Role.values()).map(r -> new Option(r.name(), r.label, r.description, null)).toList());
    }

    // ------------------------------------------------------------------ building + floors

    public void updateBuilding(BuildingRequest req) {
        String name = required(req.name(), "Building name", 80);
        String campus = optional(req.campus(), 80);
        String description = optional(req.description(), 1000);
        engine.changeStructure(() -> {
            Building b = buildings.findAll().stream().findFirst().orElseThrow();
            b.name = name;
            b.campus = campus;
            b.description = description;
            return buildings.save(b);
        });
        engine.adminLog("updated the building details");
    }

    public Created createFloor(FloorRequest req) {
        int level = floorLevel(req.level(), null);
        String name = required(req.name(), "Floor name", 60);
        Floor f = engine.changeStructure(() ->
                floors.save(new Floor(buildings.findAll().stream().findFirst().orElseThrow(), level, name)));
        engine.adminLog("added floor " + name);
        return new Created(f.id);
    }

    public void updateFloor(long id, FloorRequest req) {
        Floor existing = floor(id);
        int level = floorLevel(req.level(), id);
        String name = required(req.name(), "Floor name", 60);
        engine.changeStructure(() -> {
            existing.levelNo = level;
            existing.name = name;
            return floors.save(existing);
        });
        engine.adminLog("updated floor " + name);
    }

    public void deleteFloor(long id) {
        Floor f = floor(id);
        long n = rooms.countByFloorId(id);
        if (n > 0) throw bad(f.name + " still has " + n + " room" + (n == 1 ? "" : "s") + ". Move or delete them first.");
        engine.changeStructure(() -> {
            floors.delete(f);
            return null;
        });
        engine.adminLog("deleted floor " + f.name);
    }

    private int floorLevel(Integer level, Long selfId) {
        if (level == null || level < -3 || level > 20) throw bad("Floor level must be between -3 and 20");
        boolean taken = floors.findAll().stream().anyMatch(f -> f.levelNo == level && !f.id.equals(selfId));
        if (taken) throw bad("Level " + level + " already exists");
        return level;
    }

    // ------------------------------------------------------------------ rooms

    public Created createRoom(RoomRequest req) {
        Room r = new Room(null, null, null, null, 0, 0, 0, 0, 0);
        applyRoom(r, req, null);
        Room saved = engine.changeStructure(() -> {
            Room s = rooms.save(r);
            if (!Boolean.FALSE.equals(req.standardDevices())) devices.saveAll(DataSeeder.standardDevices(s));
            return s;
        });
        engine.adminLog("added room " + saved.code + " " + saved.name);
        return new Created(saved.id);
    }

    public void updateRoom(long id, RoomRequest req) {
        // Read and write inside the engine lock so a concurrent tick (e.g. a setpoint change) isn't overwritten.
        Room r = engine.changeStructure(() -> {
            Room fresh = room(id);
            applyRoom(fresh, req, id);
            Room s = rooms.save(fresh);
            // Server-room cooling is essential: make sure it is running if the room just became a server room.
            for (Device d : devices.findByRoomId(id)) {
                d.room = s;
                if (d.isEssential() && d.status == DeviceStatus.OFF) {
                    d.status = DeviceStatus.ON;
                    devices.save(d);
                }
            }
            return s;
        });
        engine.adminLog("updated room " + r.code + " " + r.name);
    }

    public void deleteRoom(long id) {
        Room r = room(id);
        engine.changeStructure(() -> {
            devices.deleteAll(devices.findByRoomId(id));
            rooms.delete(r);
            return null;
        });
        engine.adminLog("deleted room " + r.code + " " + r.name + " and its devices");
    }

    private void applyRoom(Room r, RoomRequest req, Long selfId) {
        if (req.floorId() == null) throw bad("Choose a floor");
        Floor f = floor(req.floorId());
        String code = required(req.code(), "Room code", 12).toUpperCase(Locale.ROOT);
        boolean codeTaken = rooms.findAll().stream()
                .anyMatch(o -> o.code.equalsIgnoreCase(code) && !o.id.equals(selfId));
        if (codeTaken) throw bad("Room code " + code + " is already used");
        String name = required(req.name(), "Room name", 60);
        RoomType type = parse(RoomType.class, req.type(), "room type");
        if (req.capacity() == null || req.capacity() < 0 || req.capacity() > 1000) throw bad("Capacity must be between 0 and 1000");
        if (req.x() == null || req.y() == null || req.w() == null || req.h() == null) throw bad("Give the room's position and size");
        double x = Math.round(req.x()), y = Math.round(req.y()), w = Math.round(req.w()), h = Math.round(req.h());
        checkLayout(f.id, selfId, x, y, w, h);
        double setpoint = req.setpoint() == null ? (type == RoomType.SERVER_ROOM ? 21 : 24) : req.setpoint();
        if (setpoint < 16 || setpoint > 30) throw bad("AC setpoint must be between 16 and 30 °C");

        r.floor = f;
        r.code = code;
        r.name = name;
        r.type = type;
        r.capacity = req.capacity();
        r.posX = x;
        r.posY = y;
        r.width = w;
        r.height = h;
        r.setpoint = Math.round(setpoint * 2) / 2.0;
    }

    private void checkLayout(long floorId, Long selfId, double x, double y, double w, double h) {
        if (w < 80 || h < 80) throw bad("Rooms must be at least 80 × 80 on the plan");
        if (x < MIN_X || y < MIN_Y || x + w > MAX_X || y + h > MAX_Y) {
            throw bad("The room must fit inside the floor outline (x 12 to 988, y 12 to 588)");
        }
        if (y < CORRIDOR_BOTTOM && y + h > CORRIDOR_TOP) throw bad("The room overlaps the corridor (y 266 to 334)");
        for (Room o : rooms.findByFloorId(floorId)) {
            if (o.id.equals(selfId)) continue;
            boolean overlap = x < o.posX + o.width && o.posX < x + w && y < o.posY + o.height && o.posY < y + h;
            if (overlap) throw bad("The room overlaps " + o.code + " " + o.name);
        }
    }

    // ------------------------------------------------------------------ devices

    public Created createDevice(DeviceRequest req) {
        Room r = room(req.roomId());
        DeviceType type = parse(DeviceType.class, req.type(), "device type");
        Device d = new Device(r, required(req.name(), "Device name", 60), type, DeviceStatus.OFF);
        d.watts(watts(req.ratedWatts(), type));
        if (d.isEssential()) d.status = DeviceStatus.ON;
        Device saved = engine.changeStructure(() -> devices.save(d));
        engine.adminLog("added " + d.name + " to " + r.name);
        return new Created(saved.id);
    }

    public void updateDevice(long id, DeviceRequest req) {
        DeviceType type = parse(DeviceType.class, req.type(), "device type");
        String name = required(req.name(), "Device name", 60);
        double w = watts(req.ratedWatts(), type);
        Device saved = engine.changeStructure(() -> {
            // Re-read inside the engine lock so the device's current on/off status is kept.
            Device d = devices.findById(id).orElseThrow(() -> notFound("device " + id));
            d.room = req.roomId() == null ? d.room : room(req.roomId());
            d.name = name;
            d.type = type;
            d.ratedWatts = w;
            if (d.isEssential() && d.status == DeviceStatus.OFF) d.status = DeviceStatus.ON;
            return devices.save(d);
        });
        engine.adminLog("updated " + name + " in " + saved.room.name);
    }

    public void deleteDevice(long id) {
        Device d = devices.findById(id).orElseThrow(() -> notFound("device " + id));
        engine.changeStructure(() -> {
            devices.delete(d);
            return null;
        });
        engine.adminLog("removed " + d.name + " from " + d.room.name);
    }

    private static double watts(Double w, DeviceType type) {
        double v = w == null ? type.defaultWatts : w;
        if (v < 1 || v > 50_000) throw bad("Rated power must be between 1 W and 50 kW");
        return Math.round(v);
    }

    // ------------------------------------------------------------------ users

    public List<UserDto> users(String me) {
        return users.findAll().stream()
                .sorted((a, b) -> a.role != b.role ? b.role.compareTo(a.role) : a.username.compareToIgnoreCase(b.username))
                .map(u -> toDto(u, me)).toList();
    }

    public Created createUser(UserRequest req) {
        String username = required(req.username(), "Username", 32).toLowerCase(Locale.ROOT);
        if (!username.matches("[a-z0-9._-]{3,32}")) {
            throw bad("Usernames are 3 to 32 characters: letters, digits, dot, dash or underscore");
        }
        if (users.findByUsernameIgnoreCase(username).isPresent()) throw bad("Username " + username + " is taken");
        Role role = parse(Role.class, req.role(), "role");
        AppUser u = new AppUser(username, displayName(req.displayName(), username), encoder.encode(password(req.password())), role);
        u.enabled = !Boolean.FALSE.equals(req.enabled());
        users.save(u);
        engine.adminLog("created " + role.label.toLowerCase(Locale.ROOT) + " account " + username);
        return new Created(u.id);
    }

    public void updateUser(long id, UserRequest req, String me) {
        AppUser u = users.findById(id).orElseThrow(() -> notFound("user " + id));
        boolean self = u.username.equalsIgnoreCase(me);
        Role role = req.role() == null ? u.role : parse(Role.class, req.role(), "role");
        boolean enabled = req.enabled() == null ? u.enabled : req.enabled();
        if (self && role != u.role) throw bad("You can't change your own role");
        if (self && !enabled) throw bad("You can't disable your own account");
        if (u.role == Role.ADMIN && u.enabled && (role != Role.ADMIN || !enabled) && users.countByRoleAndEnabledTrue(Role.ADMIN) <= 1) {
            throw bad("TwinSpace needs at least one active admin");
        }
        boolean signOut = role != u.role || enabled != u.enabled;
        u.displayName = displayName(req.displayName(), u.username);
        u.role = role;
        u.enabled = enabled;
        if (req.password() != null && !req.password().isBlank()) {
            u.passwordHash = encoder.encode(password(req.password()));
            signOut |= !self;
        }
        users.save(u);
        if (signOut) expireSessions(u.username);
        engine.adminLog("updated account " + u.username);
    }

    public void deleteUser(long id, String me) {
        AppUser u = users.findById(id).orElseThrow(() -> notFound("user " + id));
        if (u.username.equalsIgnoreCase(me)) throw bad("You can't delete your own account");
        if (u.role == Role.ADMIN && u.enabled && users.countByRoleAndEnabledTrue(Role.ADMIN) <= 1) {
            throw bad("TwinSpace needs at least one active admin");
        }
        users.delete(u);
        expireSessions(u.username);
        engine.adminLog("deleted account " + u.username);
    }

    /** Signs a user out everywhere, so a changed role or a removed account takes effect immediately. */
    private void expireSessions(String username) {
        for (Object principal : sessions.getAllPrincipals()) {
            if (principal instanceof UserDetails ud && ud.getUsername().equalsIgnoreCase(username)) {
                sessions.getAllSessions(principal, false).forEach(SessionInformation::expireNow);
            }
        }
    }

    private static UserDto toDto(AppUser u, String me) {
        return new UserDto(u.id, u.username, u.displayName, u.role.name(), u.role.label, u.enabled,
                u.username.equalsIgnoreCase(me));
    }

    private static String displayName(String s, String fallback) {
        String v = optional(s, 60);
        return v == null ? fallback : v;
    }

    private static String password(String p) {
        if (p == null || p.length() < 8) throw bad("Passwords need at least 8 characters");
        if (p.length() > 72) throw bad("Passwords can be at most 72 characters");
        return p;
    }

    // ------------------------------------------------------------------ helpers

    private Floor floor(long id) {
        return floors.findById(id).orElseThrow(() -> notFound("floor " + id));
    }

    private Room room(Long id) {
        if (id == null) throw bad("Choose a room");
        return rooms.findById(id).orElseThrow(() -> notFound("room " + id));
    }

    private static String required(String s, String what, int max) {
        String v = optional(s, max);
        if (v == null) throw bad(what + " is required");
        return v;
    }

    private static String optional(String s, int max) {
        if (s == null || s.isBlank()) return null;
        String v = s.trim();
        if (v.length() > max) throw bad("Keep it under " + max + " characters: " + v.substring(0, 20) + "…");
        return v;
    }

    private static <E extends Enum<E>> E parse(Class<E> type, String value, String what) {
        try {
            return Enum.valueOf(type, value);
        } catch (RuntimeException e) {
            throw bad("Choose a valid " + what);
        }
    }

    private static ResponseStatusException bad(String msg) {
        return new ResponseStatusException(HttpStatus.BAD_REQUEST, msg);
    }

    private static ResponseStatusException notFound(String what) {
        return new ResponseStatusException(HttpStatus.NOT_FOUND, "No " + what);
    }
}
