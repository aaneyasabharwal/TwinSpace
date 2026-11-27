package com.example.TwinSpace.domain;

import jakarta.persistence.*;

@Entity
@Table(name = "devices")
public class Device {
    @Id @GeneratedValue(strategy = GenerationType.IDENTITY)
    public Long id;
    public String name;
    @Enumerated(EnumType.STRING)
    public DeviceType type;
    @Enumerated(EnumType.STRING)
    public DeviceStatus status = DeviceStatus.OFF;
    public double ratedWatts;
    @ManyToOne(optional = false)
    public Room room;

    protected Device() {}

    public Device(Room room, String name, DeviceType type, DeviceStatus status) {
        this.room = room;
        this.name = name;
        this.type = type;
        this.status = status;
        this.ratedWatts = type.defaultWatts;
    }

    public Device watts(double w) { this.ratedWatts = w; return this; }

    public boolean isOn() { return status == DeviceStatus.ON; }

    /** Must run 24x7: never switched off by occupants, smart mode or "all off" (e.g. server-room cooling). */
    public boolean isEssential() {
        return type.alwaysOn || (type == DeviceType.AC && room != null && room.type == RoomType.SERVER_ROOM);
    }
}
