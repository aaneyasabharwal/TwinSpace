package com.example.TwinSpace.domain;

import jakarta.persistence.*;

@Entity
@Table(name = "floors")
public class Floor {
    @Id @GeneratedValue(strategy = GenerationType.IDENTITY)
    public Long id;
    @Column(name = "floor_level")
    public int levelNo;
    public String name;
    @ManyToOne(optional = false)
    public Building building;

    protected Floor() {}

    public Floor(Building building, int levelNo, String name) {
        this.building = building;
        this.levelNo = levelNo;
        this.name = name;
    }
}
