package com.example.TwinSpace.domain;

import jakarta.persistence.*;
import java.time.LocalDateTime;

/**
 * A SIMULATED historical sensor sample for one room, stored every 15 simulated minutes. Written in bulk by
 * {@link com.example.TwinSpace.sim.HistoryWriter}; read by analytics through aggregate queries.
 */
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
    /** Light level in lux (nullable so older databases can be upgraded in place). */
    public Integer lux;
    /** Devices switched on in the room at the time of the sample. */
    public Integer devicesOn;
    /** Id of the scenario running when the sample was taken, or null in normal operation. */
    @Column(length = 40)
    public String scenario;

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

    public SensorReading withExtras(int lux, int devicesOn, String scenario) {
        this.lux = lux;
        this.devicesOn = devicesOn;
        this.scenario = scenario;
        return this;
    }
}
