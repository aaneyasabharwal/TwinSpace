package com.example.TwinSpace.domain;

import static com.example.TwinSpace.domain.DeviceStatus.OFF;
import static com.example.TwinSpace.domain.DeviceStatus.ON;

import com.example.TwinSpace.config.BuildingConfig;
import java.util.ArrayList;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.CommandLineRunner;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

/**
 * Seeds an empty database with the demo building from {@link BuildingConfig} and, when there are no users
 * yet, one DEMO account per role. Both steps are idempotent: they only run when their tables are empty, so a
 * restart against a persistent database never duplicates anything. (Synthetic sensor history is generated
 * separately by the engine, which also checks for existing data first.)
 */
@Component
public class DataSeeder implements CommandLineRunner {

    private static final Logger LOG = LoggerFactory.getLogger(DataSeeder.class);

    private final BuildingRepository buildings;
    private final FloorRepository floors;
    private final RoomRepository rooms;
    private final DeviceRepository devices;
    private final AppUserRepository users;
    private final PasswordEncoder encoder;
    private final BuildingConfig config;
    private final boolean demoUsers;

    public DataSeeder(BuildingRepository buildings, FloorRepository floors, RoomRepository rooms,
                      DeviceRepository devices, AppUserRepository users, PasswordEncoder encoder,
                      BuildingConfig config, @Value("${twinspace.demo-users:true}") boolean demoUsers) {
        this.buildings = buildings;
        this.floors = floors;
        this.rooms = rooms;
        this.devices = devices;
        this.users = users;
        this.encoder = encoder;
        this.config = config;
        this.demoUsers = demoUsers;
    }

    @Override
    @Transactional
    public void run(String... args) {
        if (users.count() == 0 && demoUsers) {
            // DEMO credentials for evaluation only; documented in the README. Disable with twinspace.demo-users=false.
            users.save(new AppUser("admin", "Campus Admin", encoder.encode("admin123"), Role.ADMIN));
            users.save(new AppUser("operator", "Facilities Operator", encoder.encode("operator123"), Role.OPERATOR));
            users.save(new AppUser("viewer", "Guest Viewer", encoder.encode("viewer123"), Role.VIEWER));
            LOG.warn("Created DEMO accounts admin / operator / viewer. Do not use these on a shared server.");
        }
        if (buildings.count() > 0) return;

        BuildingConfig.BuildingInfo info = config.building();
        Building b = buildings.save(new Building(info.name(), info.campus(), info.description()));
        for (BuildingConfig.FloorConfig fc : config.floors()) {
            Floor f = floors.save(new Floor(b, fc.level(), fc.name()));
            for (BuildingConfig.RoomConfig rc : fc.rooms()) {
                Room r = new Room(f, rc.code(), rc.name(), rc.type(), rc.capacity(), rc.x(), rc.y(), rc.w(), rc.h());
                r.setpoint = rc.setpoint() != null ? rc.setpoint() : defaultSetpoint(rc.type());
                r = rooms.save(r);
                devices.saveAll(standardDevices(r, rc.devices()));
            }
        }
        LOG.info("Seeded demo building '{}' with {} rooms from the building configuration", info.name(), config.roomCount());
    }

    public static double defaultSetpoint(RoomType type) {
        return type == RoomType.SERVER_ROOM ? 21 : 24;
    }

    /** The usual equipment for a room of this type (used for rooms an admin adds). */
    public static List<Device> standardDevices(Room r) {
        return standardDevices(r, null);
    }

    /**
     * Climate control, lighting and an environmental sensor for every room, plus type-specific equipment.
     * {@code extras} (from the configuration) replace the type's default extras when given.
     */
    public static List<Device> standardDevices(Room r, List<BuildingConfig.DeviceConfig> extras) {
        List<Device> d = new ArrayList<>();
        int acCount = switch (r.type) {
            case LECTURE_HALL, SEMINAR_HALL, LIBRARY, COMPUTER_LAB -> 3;
            case CLASSROOM, SCIENCE_LAB, LOBBY, SERVER_ROOM -> 2;
            case OFFICE, MEETING_ROOM -> 1;
            case UTILITY -> 0;
        };
        for (int i = 1; i <= acCount; i++) {
            if (r.type == RoomType.SERVER_ROOM) {
                d.add(new Device(r, "Precision AC " + i, DeviceType.AC, ON).watts(2600));
            } else {
                d.add(new Device(r, acCount == 1 ? "Split AC" : "AC unit " + i, DeviceType.AC, OFF));
            }
        }
        double area = r.width * r.height / 50_000.0;
        d.add(new Device(r, "Ceiling lights", DeviceType.LIGHTING, OFF).watts(Math.round(280 * area / 10.0) * 10));

        if (extras != null && !extras.isEmpty()) {
            for (BuildingConfig.DeviceConfig e : extras) {
                Device dev = new Device(r, e.name(), e.type(), Boolean.TRUE.equals(e.on()) ? ON : OFF);
                if (e.watts() != null) dev.watts(e.watts());
                d.add(dev);
            }
        } else {
            addTypeDefaults(r, d);
        }
        d.add(new Device(r, "IoT env. sensor", DeviceType.SENSOR, ON));
        return d;
    }

    private static void addTypeDefaults(Room r, List<Device> d) {
        switch (r.type) {
            case LECTURE_HALL, SEMINAR_HALL -> {
                d.add(new Device(r, "Projector", DeviceType.PROJECTOR, OFF));
                d.add(new Device(r, "PA system", DeviceType.LAB_EQUIPMENT, OFF).watts(300));
            }
            case CLASSROOM -> {
                d.add(new Device(r, "Ceiling fans", DeviceType.FAN, OFF));
                d.add(new Device(r, "Smart board", DeviceType.SMART_BOARD, OFF));
            }
            case COMPUTER_LAB -> {
                d.add(new Device(r, "Workstations row 1-2", DeviceType.COMPUTER, OFF));
                d.add(new Device(r, "Workstations row 3-4", DeviceType.COMPUTER, OFF));
                d.add(new Device(r, "Workstations row 5-6", DeviceType.COMPUTER, OFF));
                d.add(new Device(r, "Projector", DeviceType.PROJECTOR, OFF));
            }
            case SCIENCE_LAB -> {
                d.add(new Device(r, "Bench equipment", DeviceType.LAB_EQUIPMENT, OFF).watts(900));
                d.add(new Device(r, "Ceiling fans", DeviceType.FAN, OFF));
            }
            case LIBRARY -> {
                d.add(new Device(r, "Catalogue kiosks", DeviceType.COMPUTER, OFF).watts(600));
                d.add(new Device(r, "Ceiling fans", DeviceType.FAN, OFF).watts(480));
            }
            case OFFICE -> d.add(new Device(r, "Desktop PCs", DeviceType.COMPUTER, OFF).watts(Math.max(300, r.capacity * 120)));
            case MEETING_ROOM -> {
                d.add(new Device(r, "Display screen", DeviceType.SMART_BOARD, OFF).watts(180));
                d.add(new Device(r, "Video-conference kit", DeviceType.COMPUTER, OFF).watts(150));
            }
            case SERVER_ROOM -> {
                d.add(new Device(r, "Server rack 1", DeviceType.SERVER_RACK, ON));
                d.add(new Device(r, "Server rack 2", DeviceType.SERVER_RACK, ON).watts(2800));
                d.add(new Device(r, "Online UPS", DeviceType.UPS, ON));
            }
            case LOBBY -> d.add(new Device(r, "Digital signage", DeviceType.SMART_BOARD, ON).watts(150));
            case UTILITY -> d.add(new Device(r, "Exhaust fans", DeviceType.FAN, OFF).watts(120));
        }
    }
}
