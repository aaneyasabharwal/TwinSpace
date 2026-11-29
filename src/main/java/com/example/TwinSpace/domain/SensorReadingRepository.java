package com.example.TwinSpace.domain;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

/**
 * Stored synthetic readings. Analytics run as aggregate queries in the database so a 30-day range does not
 * load tens of thousands of rows into memory.
 */
public interface SensorReadingRepository extends JpaRepository<SensorReading, Long> {

    Optional<SensorReading> findTopByOrderBySimTimeDesc();

    Optional<SensorReading> findTopByRoomIdOrderBySimTimeDesc(Long roomId);

    List<SensorReading> findByRoomIdAndSimTimeAfterOrderBySimTimeAsc(Long roomId, LocalDateTime after);

    long countBySimTimeAfter(LocalDateTime after);

    long countByRoomIdAndSimTimeAfter(Long roomId, LocalDateTime after);

    /** Per sample time: [simTime, total W, total people, mean °C, max CO2, mean lux]. Null room = whole building. */
    @Query("""
            select r.simTime, sum(r.powerW), sum(r.occupancy), avg(r.temperature), max(r.co2), avg(coalesce(r.lux, 0))
            from SensorReading r
            where r.simTime > :from and (:roomId is null or r.roomId = :roomId)
            group by r.simTime order by r.simTime""")
    List<Object[]> aggregateByTime(@Param("from") LocalDateTime from, @Param("roomId") Long roomId);

    /**
     * Per room: [roomId, samples, total W, people during 09-17, samples during 09-17, samples ≥ 29 °C while
     * occupied, samples ≥ 26 °C, samples with CO2 ≥ 1000, mean °C, max CO2].
     */
    @Query("""
            select r.roomId, count(r), sum(r.powerW),
                   sum(case when extract(hour from r.simTime) >= 9 and extract(hour from r.simTime) < 17 then r.occupancy else 0 end),
                   sum(case when extract(hour from r.simTime) >= 9 and extract(hour from r.simTime) < 17 then 1 else 0 end),
                   sum(case when r.temperature >= 29 and r.occupancy > 0 then 1 else 0 end),
                   sum(case when r.temperature >= 26 then 1 else 0 end),
                   sum(case when r.co2 >= 1000 then 1 else 0 end),
                   avg(r.temperature), max(r.co2)
            from SensorReading r
            where r.simTime > :from and (:roomId is null or r.roomId = :roomId)
            group by r.roomId""")
    List<Object[]> aggregateByRoom(@Param("from") LocalDateTime from, @Param("roomId") Long roomId);
}
