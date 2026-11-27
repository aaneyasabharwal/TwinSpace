package com.example.TwinSpace.domain;

import jakarta.persistence.*;

@Entity
@Table(name = "buildings")
public class Building {
    @Id @GeneratedValue(strategy = GenerationType.IDENTITY)
    public Long id;
    public String name;
    public String campus;
    @Column(length = 1000)
    public String description;

    protected Building() {}

    public Building(String name, String campus, String description) {
        this.name = name;
        this.campus = campus;
        this.description = description;
    }
}
