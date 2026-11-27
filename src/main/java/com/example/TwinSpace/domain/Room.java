package com.example.TwinSpace.domain;

import jakarta.persistence.*;

/** A physical space on a floor. Layout coordinates are in a 1000 x 600 floor-plan grid. */
@Entity
@Table(name = "rooms")
public class Room {
    @Id @GeneratedValue(strategy = GenerationType.IDENTITY)
    public Long id;
    public String code;
    public String name;
    @Enumerated(EnumType.STRING)
    public RoomType type;
    public int capacity;
    public double posX, posY, width, height;
    /** AC setpoint in degrees Celsius. */
    public double setpoint = 24;
    @ManyToOne(optional = false)
    public Floor floor;

    protected Room() {}

    public Room(Floor floor, String code, String name, RoomType type, int capacity,
                double posX, double posY, double width, double height) {
        this.floor = floor;
        this.code = code;
        this.name = name;
        this.type = type;
        this.capacity = capacity;
        this.posX = posX;
        this.posY = posY;
        this.width = width;
        this.height = height;
    }
}
