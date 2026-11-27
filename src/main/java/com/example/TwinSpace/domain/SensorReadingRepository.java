package com.example.TwinSpace.domain;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;

public interface SensorReadingRepository extends JpaRepository<SensorReading, Long> {
    List<SensorReading> findBySimTimeAfterOrderBySimTimeAsc(LocalDateTime after);

    List<SensorReading> findByRoomIdAndSimTimeAfterOrderBySimTimeAsc(Long roomId, LocalDateTime after);

    Optional<SensorReading> findTopByOrderBySimTimeDesc();
}
