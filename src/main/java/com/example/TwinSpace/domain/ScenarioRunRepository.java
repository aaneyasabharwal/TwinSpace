package com.example.TwinSpace.domain;

import java.time.LocalDateTime;
import java.util.List;
import org.springframework.data.jpa.repository.JpaRepository;

public interface ScenarioRunRepository extends JpaRepository<ScenarioRun, Long> {
    List<ScenarioRun> findByStartedAtAfterOrderByStartedAtAsc(LocalDateTime after);

    List<ScenarioRun> findTop20ByOrderByStartedAtDesc();
}
