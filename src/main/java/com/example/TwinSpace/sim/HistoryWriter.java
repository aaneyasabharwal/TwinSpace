package com.example.TwinSpace.sim;

import com.example.TwinSpace.domain.SensorReading;
import java.sql.Timestamp;
import java.util.List;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

/**
 * Writes sensor readings with JDBC batch inserts. Thirty days of history for ~24 rooms is about 70,000 rows;
 * saving them one entity at a time through JPA (IDENTITY keys disable Hibernate batching) would make the
 * first start-up noticeably slow, so the bulk path bypasses the entity manager.
 */
@Component
public class HistoryWriter {

    private static final String INSERT = """
            insert into sensor_readings
              (room_id, sim_time, temperature, humidity, co2, occupancy, powerw, lux, devices_on, scenario)
            values (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)""";

    private final JdbcTemplate jdbc;

    public HistoryWriter(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public void write(List<SensorReading> batch) {
        if (batch.isEmpty()) return;
        jdbc.batchUpdate(INSERT, batch, 500, (ps, r) -> {
            ps.setLong(1, r.roomId);
            ps.setTimestamp(2, Timestamp.valueOf(r.simTime));
            ps.setDouble(3, r.temperature);
            ps.setDouble(4, r.humidity);
            ps.setInt(5, r.co2);
            ps.setInt(6, r.occupancy);
            ps.setDouble(7, r.powerW);
            ps.setObject(8, r.lux);
            ps.setObject(9, r.devicesOn);
            ps.setString(10, r.scenario);
        });
    }
}
