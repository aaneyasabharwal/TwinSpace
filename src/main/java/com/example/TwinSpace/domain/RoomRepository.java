package com.example.TwinSpace.domain;

import java.util.List;
import org.springframework.data.jpa.repository.JpaRepository;

public interface RoomRepository extends JpaRepository<Room, Long> {
    List<Room> findByFloorId(Long floorId);

    long countByFloorId(Long floorId);
}
