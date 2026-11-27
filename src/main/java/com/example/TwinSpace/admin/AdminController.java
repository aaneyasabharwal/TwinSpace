package com.example.TwinSpace.admin;

import com.example.TwinSpace.admin.AdminService.*;
import java.util.List;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;

/** Admin-only endpoints (access is enforced in SecurityConfig for /api/admin/**). */
@RestController
@RequestMapping("/api/admin")
public class AdminController {

    private final AdminService admin;

    public AdminController(AdminService admin) {
        this.admin = admin;
    }

    @GetMapping("/meta")
    public Meta meta() {
        return admin.meta();
    }

    @PutMapping("/building")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void building(@RequestBody BuildingRequest req) {
        admin.updateBuilding(req);
    }

    @PostMapping("/floors")
    public Created createFloor(@RequestBody FloorRequest req) {
        return admin.createFloor(req);
    }

    @PutMapping("/floors/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void updateFloor(@PathVariable long id, @RequestBody FloorRequest req) {
        admin.updateFloor(id, req);
    }

    @DeleteMapping("/floors/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void deleteFloor(@PathVariable long id) {
        admin.deleteFloor(id);
    }

    @PostMapping("/rooms")
    public Created createRoom(@RequestBody RoomRequest req) {
        return admin.createRoom(req);
    }

    @PutMapping("/rooms/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void updateRoom(@PathVariable long id, @RequestBody RoomRequest req) {
        admin.updateRoom(id, req);
    }

    @DeleteMapping("/rooms/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void deleteRoom(@PathVariable long id) {
        admin.deleteRoom(id);
    }

    @PostMapping("/devices")
    public Created createDevice(@RequestBody DeviceRequest req) {
        return admin.createDevice(req);
    }

    @PutMapping("/devices/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void updateDevice(@PathVariable long id, @RequestBody DeviceRequest req) {
        admin.updateDevice(id, req);
    }

    @DeleteMapping("/devices/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void deleteDevice(@PathVariable long id) {
        admin.deleteDevice(id);
    }

    @GetMapping("/users")
    public List<UserDto> users(Authentication auth) {
        return admin.users(auth.getName());
    }

    @PostMapping("/users")
    public Created createUser(@RequestBody UserRequest req) {
        return admin.createUser(req);
    }

    @PutMapping("/users/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void updateUser(@PathVariable long id, @RequestBody UserRequest req, Authentication auth) {
        admin.updateUser(id, req, auth.getName());
    }

    @DeleteMapping("/users/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void deleteUser(@PathVariable long id, Authentication auth) {
        admin.deleteUser(id, auth.getName());
    }
}
