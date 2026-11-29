package com.example.TwinSpace.domain;

import jakarta.persistence.*;
import java.time.LocalDateTime;

/**
 * One run of a simulation scenario, kept so analytics can show which periods of the synthetic history were
 * affected by a deliberate anomaly (HISTORY) or by a scenario someone started in the live twin (LIVE).
 */
@Entity
@Table(name = "scenario_runs", indexes = @Index(name = "idx_scenario_run_start", columnList = "startedAt"))
public class ScenarioRun {
    public enum Source { HISTORY, LIVE }

    @Id @GeneratedValue(strategy = GenerationType.IDENTITY)
    public Long id;
    @Column(nullable = false, length = 40)
    public String scenarioId;
    @Column(nullable = false)
    public String title;
    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 10)
    public Source source;
    @Column(nullable = false)
    public LocalDateTime startedAt;
    public LocalDateTime endedAt;
    @Column(length = 60)
    public String startedBy;

    protected ScenarioRun() {}

    public ScenarioRun(String scenarioId, String title, Source source, LocalDateTime startedAt, String startedBy) {
        this.scenarioId = scenarioId;
        this.title = title;
        this.source = source;
        this.startedAt = startedAt;
        this.startedBy = startedBy;
    }
}
