package com.example.TwinSpace.domain;

import jakarta.persistence.*;
import java.time.LocalDateTime;

/** A historical sensor sample for one room, stored every 15 simulated minutes. */
@Entity
@Table(name = "sensor_readings", indexes = {
        @Index(name = "idx_reading_room_time", columnList = "roomId,simTime"),
        @Index(name = "idx_reading_time", columnList = "simTime")
})
public class SensorReading {
    @Id @GeneratedValue(strategy = GenerationType.IDENTITY)
    public Long id;
    public Long roomId;
    public LocalDateTime simTime;
    public double temperature;
    public double humidity;
    public int co2;
    public int occupancy;
    public double powerW;

    protected SensorReading() {}

    public SensorReading(Long roomId, LocalDateTime simTime, double temperature, double humidity,
                         int co2, int occupancy, double powerW) {
        this.roomId = roomId;
        this.simTime = simTime;
        this.temperature = temperature;
        this.humidity = humidity;
        this.co2 = co2;
        this.occupancy = occupancy;
        this.powerW = powerW;
    }
}
