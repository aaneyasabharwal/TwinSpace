package com.example.TwinSpace.domain;

import static com.example.TwinSpace.domain.DeviceStatus.OFF;
import static com.example.TwinSpace.domain.DeviceStatus.ON;

import java.util.ArrayList;
import java.util.List;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.CommandLineRunner;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

/**
 * Seeds the database with a sample academic block (three floors, 23 rooms and their devices) and, when the
 * database has no users yet, one demo account for each role.
 * Room geometry is in a 1000 x 600 floor-plan grid; the corridor runs through y = 270..330.
 */
@Component
public class DataSeeder implements CommandLineRunner {

    private final BuildingRepository buildings;
    private final FloorRepository floors;
    private final RoomRepository rooms;
    private final DeviceRepository devices;
    private final AppUserRepository users;
    private final PasswordEncoder encoder;
    private final boolean demoUsers;

    public DataSeeder(BuildingRepository buildings, FloorRepository floors, RoomRepository rooms,
                      DeviceRepository devices, AppUserRepository users, PasswordEncoder encoder,
                      @Value("${twinspace.demo-users:true}") boolean demoUsers) {
        this.users = users;
        this.encoder = encoder;
        this.demoUsers = demoUsers;
        this.buildings = buildings;
        this.floors = floors;
        this.rooms = rooms;
        this.devices = devices;
    }

    @Override
    @Transactional
    public void run(String... args) {
        if (users.count() == 0 && demoUsers) {
            users.save(new AppUser("admin", "Campus Admin", encoder.encode("admin123"), Role.ADMIN));
            users.save(new AppUser("operator", "Facilities Operator", encoder.encode("operator123"), Role.OPERATOR));
            users.save(new AppUser("viewer", "Guest Viewer", encoder.encode("viewer123"), Role.VIEWER));
        }
        if (buildings.count() > 0) return;

        Building b = buildings.save(new Building("Academic Block A", "Main Campus",
                "Three-storey academic block with lecture halls, laboratories, a library and the campus server room."));

        Floor g = floors.save(new Floor(b, 0, "Ground Floor"));
        room(g, "G01", "Main Lobby", RoomType.LOBBY, 80, 20, 20, 240, 240);
        room(g, "G02", "Lecture Hall 1", RoomType.LECTURE_HALL, 120, 270, 20, 260, 240);
        room(g, "G03", "Lecture Hall 2", RoomType.LECTURE_HALL, 120, 540, 20, 260, 240);
        room(g, "G04", "Admin Office", RoomType.OFFICE, 15, 810, 20, 170, 240);
        room(g, "G05", "Server Room", RoomType.SERVER_ROOM, 2, 20, 340, 180, 240);
        room(g, "G06", "Classroom G-06", RoomType.CLASSROOM, 60, 210, 340, 220, 240);
        room(g, "G07", "Classroom G-07", RoomType.CLASSROOM, 60, 440, 340, 220, 240);
        room(g, "G08", "Restrooms", RoomType.UTILITY, 10, 670, 340, 120, 240);
        room(g, "G09", "Student Commons", RoomType.LOBBY, 60, 800, 340, 180, 240);

        Floor f1 = floors.save(new Floor(b, 1, "First Floor"));
        room(f1, "101", "Computer Lab A", RoomType.COMPUTER_LAB, 60, 20, 20, 300, 240);
        room(f1, "102", "Computer Lab B", RoomType.COMPUTER_LAB, 60, 330, 20, 300, 240);
        room(f1, "103", "Electronics Lab", RoomType.SCIENCE_LAB, 40, 640, 20, 340, 240);
        room(f1, "104", "Classroom 104", RoomType.CLASSROOM, 60, 20, 340, 220, 240);
        room(f1, "105", "Classroom 105", RoomType.CLASSROOM, 60, 250, 340, 220, 240);
        room(f1, "106", "Faculty Room", RoomType.OFFICE, 20, 480, 340, 200, 240);
        room(f1, "107", "HOD Office", RoomType.OFFICE, 4, 690, 340, 120, 240);
        room(f1, "108", "Restrooms", RoomType.UTILITY, 10, 820, 340, 160, 240);

        Floor f2 = floors.save(new Floor(b, 2, "Second Floor"));
        room(f2, "201", "Chemistry Lab", RoomType.SCIENCE_LAB, 40, 20, 20, 320, 240);
        room(f2, "202", "Physics Lab", RoomType.SCIENCE_LAB, 40, 350, 20, 300, 240);
        room(f2, "203", "Seminar Hall", RoomType.SEMINAR_HALL, 150, 660, 20, 320, 240);
        room(f2, "204", "Central Library", RoomType.LIBRARY, 100, 20, 340, 460, 240);
        room(f2, "205", "Robotics and Maker Lab", RoomType.SCIENCE_LAB, 30, 490, 340, 260, 240);
        room(f2, "206", "Research Office", RoomType.OFFICE, 12, 760, 340, 220, 240);
    }

    private void room(Floor floor, String code, String name, RoomType type, int capacity,
                      double x, double y, double w, double h) {
        Room r = new Room(floor, code, name, type, capacity, x, y, w, h);
        if (type == RoomType.SERVER_ROOM) r.setpoint = 21;
        r = rooms.save(r);
        devices.saveAll(standardDevices(r));
    }

    /** The usual equipment for a room of this type (used for the seed data and for rooms an admin adds). */
    public static List<Device> standardDevices(Room r) {
        List<Device> d = new ArrayList<>();
        int acCount = switch (r.type) {
            case LECTURE_HALL, SEMINAR_HALL, LIBRARY, COMPUTER_LAB -> 3;
            case CLASSROOM, SCIENCE_LAB, LOBBY, SERVER_ROOM -> 2;
            case OFFICE -> 1;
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
                switch (r.code) {
                    case "201" -> {
                        d.add(new Device(r, "Fume hood 1", DeviceType.FUME_HOOD, OFF));
                        d.add(new Device(r, "Fume hood 2", DeviceType.FUME_HOOD, OFF));
                        d.add(new Device(r, "Hot plates and stirrers", DeviceType.LAB_EQUIPMENT, OFF).watts(1500));
                    }
                    case "202" -> {
                        d.add(new Device(r, "Optics bench", DeviceType.LAB_EQUIPMENT, OFF).watts(600));
                        d.add(new Device(r, "Power supplies", DeviceType.LAB_EQUIPMENT, OFF).watts(800));
                    }
                    case "205" -> {
                        d.add(new Device(r, "3D printer A", DeviceType.PRINTER_3D, OFF));
                        d.add(new Device(r, "3D printer B", DeviceType.PRINTER_3D, OFF));
                        d.add(new Device(r, "Laser cutter", DeviceType.LAB_EQUIPMENT, OFF).watts(1800));
                    }
                    default -> {
                        d.add(new Device(r, "Oscilloscope benches", DeviceType.LAB_EQUIPMENT, OFF).watts(900));
                        d.add(new Device(r, "Soldering stations", DeviceType.LAB_EQUIPMENT, OFF).watts(700));
                    }
                }
            }
            case LIBRARY -> {
                d.add(new Device(r, "Catalogue kiosks", DeviceType.COMPUTER, OFF).watts(600));
                d.add(new Device(r, "Ceiling fans", DeviceType.FAN, OFF).watts(480));
            }
            case OFFICE -> d.add(new Device(r, "Desktop PCs", DeviceType.COMPUTER, OFF).watts(Math.max(300, r.capacity * 120)));
            case SERVER_ROOM -> {
                d.add(new Device(r, "Server rack 1", DeviceType.SERVER_RACK, ON));
                d.add(new Device(r, "Server rack 2", DeviceType.SERVER_RACK, ON).watts(2800));
                d.add(new Device(r, "Online UPS", DeviceType.UPS, ON));
            }
            case LOBBY -> d.add(new Device(r, "Digital signage", DeviceType.SMART_BOARD, ON).watts(150));
            case UTILITY -> d.add(new Device(r, "Exhaust fans", DeviceType.FAN, OFF).watts(120));
        }
        d.add(new Device(r, "IoT env. sensor", DeviceType.SENSOR, ON));
        return d;
    }
}
